package com.campuslab.booking.flow;

import com.campuslab.booking.mapper.BookingMapper;
import com.campuslab.booking.observability.BookingMetrics;
import com.campuslab.booking.observability.TraceIdFilter;
import com.campuslab.booking.store.Models.Command;
import com.campuslab.booking.store.Models.Event;
import com.campuslab.booking.store.Models.Mode;
import com.campuslab.booking.store.Models.Status;
import com.campuslab.booking.web.ApiProblem;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.LocalTransactionState;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.client.producer.TransactionListener;
import org.apache.rocketmq.client.producer.TransactionMQProducer;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.SmartLifecycle;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/** 预约命令使用 RocketMQ 事务消息（半消息 + Lua 预占 + 回查），Outbox 结果事件使用普通消息；支持 TraceId 透传与死信落库。 */
@Component
@DependsOnDatabaseInitialization
public class RocketBooking implements SmartLifecycle {
    private static final Logger LOG = LoggerFactory.getLogger(RocketBooking.class);
    private final HotStock stock;
    private final BookingTransactions bookings;
    private final BookingMapper store;
    private final ExperimentFaults faults;
    private final BookingMetrics metrics;
    private final ObjectMapper json;
    private final TransactionMQProducer requests;
    private final DefaultMQProducer results;
    private final DefaultMQPushConsumer requestConsumer;
    private final DefaultMQPushConsumer resultConsumer;
    private final String commandTopic;
    private final String resultTopic;
    private final boolean enabled;
    private final int maxReconsumeTimes;
    private volatile boolean running;

    public RocketBooking(HotStock stock, BookingTransactions bookings, BookingMapper store, ExperimentFaults faults,
                         BookingMetrics metrics, ObjectMapper json,
                         @Value("${lab.mq.nameserver}") String nameserver,
                         @Value("${lab.mq.namespace}") String prefix,
                         @Value("${lab.mq.enabled}") boolean enabled,
                         @Value("${lab.mq.max-reconsume-times:5}") int maxReconsumeTimes) {
        this.stock = stock;
        this.bookings = bookings;
        this.store = store;
        this.faults = faults;
        this.metrics = metrics;
        this.json = json;
        this.enabled = enabled;
        this.maxReconsumeTimes = maxReconsumeTimes;
        commandTopic = prefix + "-commands";
        resultTopic = prefix + "-results";
        requests = new TransactionMQProducer(prefix + "-transaction-producer");
        requests.setNamesrvAddr(nameserver);
        requests.setMqClientApiTimeout(10000);
        requests.setVipChannelEnabled(false);
        requests.setTransactionListener(new ReservationTransaction());
        results = new DefaultMQProducer(prefix + "-result-producer");
        results.setNamesrvAddr(nameserver);
        results.setMqClientApiTimeout(10000);
        results.setVipChannelEnabled(false);
        requestConsumer = consumer(prefix + "-confirm-consumer", nameserver);
        resultConsumer = consumer(prefix + "-result-consumer", nameserver);
    }

    @Override
    public void start() {
        try {
            requestConsumer.subscribe(commandTopic, "*");
            requestConsumer.registerMessageListener((MessageListenerConcurrently) (messages, context) -> {
                for (MessageExt message : messages) {
                    String traceId = message.getUserProperty(TraceIdFilter.TRACE_ID_KEY);
                    if (traceId != null && !traceId.isBlank()) {
                        MDC.put(TraceIdFilter.TRACE_ID_KEY, traceId);
                    }
                    try {
                        Command command = json.readValue(message.getBody(), Command.class);
                        if (message.getReconsumeTimes() > 0) {
                            faults.redelivery();
                        }
                        bookings.confirm(command);
                        // confirm 返回时 SQL 已提交，此处模拟提交后、ACK 前故障以验证消费幂等。
                        if (faults.take(command.slotId(), ExperimentFaults.Fault.CONSUMER_RETRY)) {
                            return ConsumeConcurrentlyStatus.RECONSUME_LATER;
                        }
                    } catch (Exception error) {
                        if (shouldPersistDeadLetter(message, error)) {
                            persistDeadLetter(commandTopic, message, error);
                            continue;
                        }
                        LOG.warn("确认预约失败，RocketMQ 将重投 key={}, reconsume={}",
                                message.getKeys(), message.getReconsumeTimes(), error);
                        return ConsumeConcurrentlyStatus.RECONSUME_LATER;
                    } finally {
                        MDC.remove(TraceIdFilter.TRACE_ID_KEY);
                    }
                }
                return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
            });
            resultConsumer.subscribe(resultTopic, "*");
            resultConsumer.registerMessageListener((MessageListenerConcurrently) (messages, context) -> {
                for (MessageExt message : messages) {
                    String traceId = message.getUserProperty(TraceIdFilter.TRACE_ID_KEY);
                    if (traceId != null && !traceId.isBlank()) {
                        MDC.put(TraceIdFilter.TRACE_ID_KEY, traceId);
                    }
                    try {
                        Event event = json.readValue(message.getBody(), Event.class);
                        if (event.mode() == Mode.HOT) {
                            long applied = stock.apply(event);
                            if (applied == 0 && releases(event.status())) {
                                faults.repeatedRelease();
                            }
                        }
                        store.addNotice(event);
                    } catch (Exception error) {
                        if (shouldPersistDeadLetter(message, error)) {
                            persistDeadLetter(resultTopic, message, error);
                            continue;
                        }
                        LOG.warn("发布结果消费失败，RocketMQ 将重投 key={}, reconsume={}",
                                message.getKeys(), message.getReconsumeTimes(), error);
                        return ConsumeConcurrentlyStatus.RECONSUME_LATER;
                    } finally {
                        MDC.remove(TraceIdFilter.TRACE_ID_KEY);
                    }
                }
                return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
            });
            requests.start();
            results.start();
            requestConsumer.start();
            resultConsumer.start();
            running = true;
        } catch (Exception error) {
            stop();
            throw new IllegalStateException("RocketMQ startup failed at the configured nameserver", error);
        }
    }

    @Override
    public void stop() {
        running = false;
        resultConsumer.shutdown();
        requestConsumer.shutdown();
        results.shutdown();
        requests.shutdown();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public boolean isAutoStartup() {
        return enabled;
    }

    /** 半消息得到 Broker 确认以后，客户端在同一调用中执行本地事务回调。 */
    public String submit(Command command) {
        Attempt attempt = new Attempt(command);
        try {
            Message message = new Message(commandTopic, "reserve", command.requestId(), json.writeValueAsBytes(command));
            attachTraceId(message);
            var sent = requests.sendMessageInTransaction(message, attempt);
            if (sent.getSendStatus() != SendStatus.SEND_OK) {
                throw ApiProblem.unavailable("MESSAGE_NOT_DURABLE");
            }
        } catch (ApiProblem error) {
            throw error;
        } catch (Exception error) {
            if (error instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            LOG.warn("预约命令投递结果不明，按相同幂等键重试 {}", command.requestId(), error);
            throw ApiProblem.unavailable("RETRY_SAME_IDEMPOTENCY_KEY");
        }
        if (attempt.result == null) {
            throw ApiProblem.unavailable("RETRY_SAME_IDEMPOTENCY_KEY");
        }
        return attempt.result;
    }

    public void publish(Event event) throws Exception {
        Message message = new Message(resultTopic, event.status().name(), Long.toString(event.id()),
                json.writeValueAsBytes(event));
        attachTraceId(message);
        if (results.send(message, 2500).getSendStatus() != SendStatus.SEND_OK) {
            throw new IllegalStateException("Broker did not confirm outbox event " + event.id());
        }
    }

    static boolean releases(Status status) {
        return status == Status.CANCELLED || status == Status.NO_SHOW || status == Status.FAILED;
    }

    private void attachTraceId(Message message) {
        String traceId = MDC.get(TraceIdFilter.TRACE_ID_KEY);
        if (traceId != null && !traceId.isBlank()) {
            message.putUserProperty(TraceIdFilter.TRACE_ID_KEY, traceId);
        }
    }

    private boolean shouldPersistDeadLetter(MessageExt message, Exception error) {
        if (isNonRetryable(error)) {
            return true;
        }
        return message.getReconsumeTimes() >= maxReconsumeTimes;
    }

    private static boolean isNonRetryable(Exception error) {
        if (error instanceof JsonProcessingException || error instanceof IllegalArgumentException) {
            return true;
        }
        return error instanceof ApiProblem problem && problem.status().is4xxClientError();
    }

    private void persistDeadLetter(String topic, MessageExt message, Exception error) {
        String payload = message.getBody() == null ? "" : new String(message.getBody(), StandardCharsets.UTF_8);
        String errorType = error.getClass().getSimpleName();
        String errorMsg = error.getMessage() == null ? "" : error.getMessage();
        if (errorMsg.length() > 500) {
            errorMsg = errorMsg.substring(0, 500);
        }
        try {
            store.insertDeadLetter(topic, message.getMsgId(), message.getKeys(), payload,
                    errorType, errorMsg, message.getReconsumeTimes(), System.currentTimeMillis());
            metrics.recordDlq(topic, errorType);
            LOG.error("消息已落入死信表 topic={}, key={}, errorType={}, reconsume={}",
                    topic, message.getKeys(), errorType, message.getReconsumeTimes());
        } catch (Exception dbError) {
            LOG.error("写入死信表失败 topic={}, key={}", topic, message.getKeys(), dbError);
        }
    }

    private DefaultMQPushConsumer consumer(String group, String nameserver) {
        DefaultMQPushConsumer consumer = new DefaultMQPushConsumer(group);
        consumer.setNamesrvAddr(nameserver);
        consumer.setMqClientApiTimeout(10000);
        consumer.setVipChannelEnabled(false);
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET);
        consumer.setConsumeThreadMin(4);
        consumer.setConsumeThreadMax(12);
        return consumer;
    }

    private final class ReservationTransaction implements TransactionListener {
        @Override
        public LocalTransactionState executeLocalTransaction(Message message, Object context) {
            Attempt attempt = (Attempt) context;
            try {
                attempt.result = stock.reserve(attempt.command);
            } catch (DataAccessException error) {
                return LocalTransactionState.UNKNOW;
            }
            long slot = attempt.command.slotId();
            if ("PENDING".equals(attempt.result)) {
                if (faults.take(slot, ExperimentFaults.Fault.TRANSACTION_UNKNOWN)) {
                    return LocalTransactionState.UNKNOW;
                }
                if (faults.take(slot, ExperimentFaults.Fault.ABANDON_PREHOLD)) {
                    return LocalTransactionState.ROLLBACK_MESSAGE;
                }
            }
            return decision(attempt.result);
        }

        @Override
        public LocalTransactionState checkLocalTransaction(MessageExt message) {
            try {
                Command command = json.readValue(message.getBody(), Command.class);
                HotStock.Receipt receipt = stock.receipt(command.slotId(), command.requestId());
                LocalTransactionState state = receipt == null || receipt.userId() != command.userId()
                        ? LocalTransactionState.UNKNOW : decision(receipt.state());
                metrics.recordTxCheck(state.name());
                if (state == LocalTransactionState.COMMIT_MESSAGE) {
                    faults.committedCheck();
                    LOG.info("Broker 回查确认预占 {}", command.requestId());
                }
                return state;
            } catch (Exception error) {
                metrics.recordTxCheck("ERROR");
                LOG.debug("预占回查暂时无法确认 {}", message.getKeys(), error);
                return LocalTransactionState.UNKNOW;
            }
        }

        private LocalTransactionState decision(String state) {
            if (state == null) {
                return LocalTransactionState.UNKNOW;
            }
            return switch (state) {
                case "PENDING", "CONFIRMED", "CHECKED_IN", "CANCELLED", "NO_SHOW" ->
                        LocalTransactionState.COMMIT_MESSAGE;
                default -> LocalTransactionState.ROLLBACK_MESSAGE;
            };
        }
    }

    private static final class Attempt {
        private final Command command;
        private String result;

        private Attempt(Command command) {
            this.command = command;
        }
    }
}

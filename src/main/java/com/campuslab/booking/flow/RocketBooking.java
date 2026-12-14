package com.campuslab.booking.flow;

import com.campuslab.booking.mapper.BookingMapper;
import com.campuslab.booking.store.Models.Command;
import com.campuslab.booking.store.Models.Event;
import com.campuslab.booking.store.Models.Mode;
import com.campuslab.booking.store.Models.Status;
import com.campuslab.booking.web.ApiProblem;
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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.SmartLifecycle;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/** 预约命令使用 RocketMQ 事务消息，Outbox 结果事件使用普通消息。 */
@Component
@DependsOnDatabaseInitialization
public class RocketBooking implements SmartLifecycle {
    private static final Logger LOG = LoggerFactory.getLogger(RocketBooking.class);
    private final HotStock stock;
    private final BookingTransactions bookings;
    private final BookingMapper store;
    private final ExperimentFaults faults;
    private final ObjectMapper json;
    private final TransactionMQProducer requests;
    private final DefaultMQProducer results;
    private final DefaultMQPushConsumer requestConsumer;
    private final DefaultMQPushConsumer resultConsumer;
    private final String commandTopic;
    private final String resultTopic;
    private final boolean enabled;
    private volatile boolean running;

    public RocketBooking(HotStock stock, BookingTransactions bookings, BookingMapper store, ExperimentFaults faults,
                         ObjectMapper json, @Value("${lab.mq.nameserver}") String nameserver,
                         @Value("${lab.mq.namespace}") String prefix, @Value("${lab.mq.enabled}") boolean enabled) {
        this.stock = stock;
        this.bookings = bookings;
        this.store = store;
        this.faults = faults;
        this.json = json;
        this.enabled = enabled;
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
                    try {
                        Command command = json.readValue(message.getBody(), Command.class);
                        if (message.getReconsumeTimes() > 0) {
                            faults.redelivery();
                        }
                        bookings.confirm(command);
                        // confirm 返回时 SQL 已提交。此处模拟提交以后、ACK 以前的故障。
                        if (faults.take(command.slotId(), ExperimentFaults.Fault.CONSUMER_RETRY)) {
                            return ConsumeConcurrentlyStatus.RECONSUME_LATER;
                        }
                    } catch (Exception error) {
                        LOG.warn("确认预约失败，RocketMQ 将重投 {}", message.getKeys(), error);
                        return ConsumeConcurrentlyStatus.RECONSUME_LATER;
                    }
                }
                return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
            });
            resultConsumer.subscribe(resultTopic, "*");
            resultConsumer.registerMessageListener((MessageListenerConcurrently) (messages, context) -> {
                for (MessageExt message : messages) {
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
                        LOG.warn("发布结果的消费处理失败，RocketMQ 将重投 {}", message.getKeys(), error);
                        return ConsumeConcurrentlyStatus.RECONSUME_LATER;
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
    String submit(Command command) {
        Attempt attempt = new Attempt(command);
        try {
            Message message = new Message(commandTopic, "reserve", command.requestId(), json.writeValueAsBytes(command));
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

    void publish(Event event) throws Exception {
        Message message = new Message(resultTopic, event.status().name(), Long.toString(event.id()),
                json.writeValueAsBytes(event));
        if (results.send(message, 2500).getSendStatus() != SendStatus.SEND_OK) {
            throw new IllegalStateException("Broker did not confirm outbox event " + event.id());
        }
    }

    static boolean releases(Status status) {
        return status == Status.CANCELLED || status == Status.NO_SHOW || status == Status.FAILED;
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
                if (state == LocalTransactionState.COMMIT_MESSAGE) {
                    faults.committedCheck();
                    LOG.info("Broker 回查确认预占 {}", command.requestId());
                }
                return state;
            } catch (Exception error) {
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

package com.campuslab.booking.flow;

import com.campuslab.booking.entity.LabBooking;
import com.campuslab.booking.entity.LabSlot;
import com.campuslab.booking.mapper.BookingMapper;
import com.campuslab.booking.observability.BookingMetrics;
import com.campuslab.booking.store.Models.Command;
import com.campuslab.booking.store.Models.Event;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/** 后台可靠调度：Outbox SKIP LOCKED 多实例发布与死信流转、孤立预占超时补偿、未签到自动释放。 */
@Component
@ConditionalOnProperty(name = "lab.mq.enabled", havingValue = "true")
public class BookingJobs {
    private static final Logger LOG = LoggerFactory.getLogger(BookingJobs.class);
    private final BookingMapper store;
    private final BookingTransactions bookings;
    private final HotStock stock;
    private final SlotCatalog slots;
    private final RocketBooking messages;
    private final ExperimentFaults faults;
    private final BookingMetrics metrics;
    private final long pendingTimeout;
    private final int maxOutboxAttempts;
    private final long outboxLeaseMs;
    private final int outboxBatchSize;

    public BookingJobs(BookingMapper store, BookingTransactions bookings, HotStock stock, SlotCatalog slots,
                       RocketBooking messages, ExperimentFaults faults, BookingMetrics metrics,
                       @Value("${lab.pending-timeout-ms:120000}") long pendingTimeout,
                       @Value("${lab.outbox.max-attempts:8}") int maxOutboxAttempts,
                       @Value("${lab.outbox.lease-ms:15000}") long outboxLeaseMs,
                       @Value("${lab.outbox.batch-size:100}") int outboxBatchSize) {
        this.store = store;
        this.bookings = bookings;
        this.stock = stock;
        this.slots = slots;
        this.messages = messages;
        this.faults = faults;
        this.metrics = metrics;
        this.pendingTimeout = pendingTimeout;
        this.maxOutboxAttempts = maxOutboxAttempts;
        this.outboxLeaseMs = outboxLeaseMs;
        this.outboxBatchSize = outboxBatchSize;
    }

    @PostConstruct
    void bindMetrics() {
        metrics.registerOutboxGauges(store::countPendingOutbox, store::countDeadOutbox);
    }

    @Scheduled(fixedDelay = 250)
    public void publishOutbox() {
        long now = System.currentTimeMillis();
        List<Event> claimed = bookings.claimDueOutbox(now, now + outboxLeaseMs, outboxBatchSize);
        for (Event event : claimed) {
            try {
                if (faults.isArmed(event.slotId(), ExperimentFaults.Fault.OUTBOX_DEAD)) {
                    throw new IllegalStateException("Simulated persistent Outbox failure for dead-letter verification");
                }
                if (faults.take(event.slotId(), ExperimentFaults.Fault.OUTBOX_FAIL)) {
                    throw new IllegalStateException("Simulated temporary Outbox publish failure");
                }
                messages.publish(event);
                if (RocketBooking.releases(event.status())
                        && faults.take(event.slotId(), ExperimentFaults.Fault.REPUBLISH_RELEASE)) {
                    throw new IllegalStateException("Simulated process failure before marking published");
                }
                store.markPublished(event.id(), System.currentTimeMillis());
            } catch (Exception error) {
                String msg = truncate(error.getMessage(), 240);
                LOG.warn("Outbox 事件 {} 发布未完成，安排退避重试或转死信，原因 {}", event.id(), msg);
                long prevDead = store.countDeadOutbox();
                store.postponeOrDead(event.id(), System.currentTimeMillis(), maxOutboxAttempts, msg);
                if (store.countDeadOutbox() > prevDead) {
                    metrics.recordOutboxDead();
                    LOG.error("Outbox 事件 {} 达到最大重试上限({})，已转入 DEAD 状态等待人工重放", event.id(), maxOutboxAttempts);
                }
            }
        }
    }

    @Scheduled(fixedDelay = 1000)
    public void expireBookings() {
        long now = System.currentTimeMillis();
        for (LabBooking booking : store.dueForCheckIn(now)) {
            try {
                bookings.expire(booking.id(), booking.userId(), now);
            } catch (RuntimeException error) {
                LOG.warn("预约 {} 超时处理失败，将在下一轮再查", booking.id(), error);
            }
        }
    }

    @Scheduled(fixedDelay = 1500)
    public void recoverPending() {
        long now = System.currentTimeMillis();
        for (LabSlot slot : slots.activeHotSlots(now, now - 2 * pendingTimeout)) {
            try {
                for (Command request : stock.stalled(slot.id(), now - pendingTimeout)) {
                    bookings.failStalled(request);
                }
            } catch (RuntimeException error) {
                LOG.debug("热时段 {} 的未确认预占扫描暂时失败", slot.id(), error);
            }
        }
    }

    private static String truncate(String text, int maxLen) {
        if (text == null) {
            return "";
        }
        return text.length() <= maxLen ? text : text.substring(0, maxLen);
    }
}

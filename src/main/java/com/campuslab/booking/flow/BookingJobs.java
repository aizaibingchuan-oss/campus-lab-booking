package com.campuslab.booking.flow;

import com.campuslab.booking.mapper.BookingMapper;
import com.campuslab.booking.entity.LabBooking;
import com.campuslab.booking.store.Models.Command;
import com.campuslab.booking.store.Models.Event;
import com.campuslab.booking.entity.LabSlot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 补发 Outbox，清理长期未确认的预占，处理未签到预约。每个业务操作独立提交。 */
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
    private final long pendingTimeout;

    public BookingJobs(BookingMapper store, BookingTransactions bookings, HotStock stock, SlotCatalog slots,
                       RocketBooking messages, ExperimentFaults faults,
                       @Value("${lab.pending-timeout-ms}") long pendingTimeout) {
        this.store = store;
        this.bookings = bookings;
        this.stock = stock;
        this.slots = slots;
        this.messages = messages;
        this.faults = faults;
        this.pendingTimeout = pendingTimeout;
    }

    @Scheduled(fixedDelay = 250)
    void publishOutbox() {
        for (Event event : store.dueEvents(System.currentTimeMillis())) {
            try {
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
                LOG.warn("Outbox 事件 {} 发布未完成，安排重试，原因 {}", event.id(), error.getMessage());
                store.postpone(event.id(), System.currentTimeMillis());
            }
        }
    }

    @Scheduled(fixedDelay = 1000)
    void expireBookings() {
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
    void recoverPending() {
        long now = System.currentTimeMillis();
        for (LabSlot slot : slots.hotSlots()) {
            if (now <= slot.opensAt() || now > slot.endsAt() + 2 * pendingTimeout) {
                continue;
            }
            try {
                for (Command request : stock.stalled(slot.id(), now - pendingTimeout)) {
                    bookings.failStalled(request);
                }
            } catch (RuntimeException error) {
                LOG.debug("热时段 {} 的未确认预占扫描暂时失败", slot.id(), error);
            }
        }
    }
}

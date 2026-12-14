package com.campuslab.booking.flow;

import com.campuslab.booking.entity.LabBooking;
import com.campuslab.booking.entity.LabSlot;
import com.campuslab.booking.mapper.BookingMapper;
import com.campuslab.booking.observability.BookingMetrics;
import com.campuslab.booking.store.Models.Command;
import com.campuslab.booking.store.Models.Event;
import com.campuslab.booking.store.Models.Mode;
import com.campuslab.booking.store.Models.Request;
import com.campuslab.booking.store.Models.Status;
import com.campuslab.booking.web.ApiProblem;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** MySQL 事务边界：无物理外键，按 requestId 幂等账本 + remain_quota 条件更新 + uk_active_booking 唯一约束兜底。 */
@Service
public class BookingTransactions {
    private final BookingMapper store;
    private final BookingMetrics metrics;

    public BookingTransactions(BookingMapper store, BookingMetrics metrics) {
        this.store = store;
        this.metrics = metrics;
    }

    @Transactional
    public Request confirm(Command command) {
        long startNanos = System.nanoTime();
        try {
            LabSlot slot = store.findSlot(command.slotId());
            if (slot == null) {
                throw ApiProblem.missing("SLOT_NOT_FOUND");
            }
            long now = System.currentTimeMillis();
            Request request = lockRequest(command, now);
            if (request.status() != Status.PROCESSING) {
                return request;
            }
            if (command.submittedAt() < slot.opensAt() || now >= slot.endsAt()) {
                return fail(request, slot, "BOOKING_WINDOW_CLOSED", now);
            }
            if (store.hasActive(slot.id(), command.userId()) > 0) {
                return fail(request, slot, "ALREADY_BOOKED", now);
            }
            if (store.decrement(slot.id()) == 0) {
                return fail(request, slot, "SOLD_OUT", now);
            }
            long deadline = Math.min(slot.endsAt(), Math.max(now, slot.startsAt()) + slot.checkInGraceMs());
            try {
                store.insertBooking(command.requestId(), slot.id(), command.userId(), deadline);
            } catch (DuplicateKeyException conflict) {
                // 并发下同一用户携带不同幂等键同时通过 hasActive 时，由 uk_active_booking 唯一索引兜底并回补库存。
                store.increment(slot.id());
                return fail(request, slot, "ALREADY_BOOKED", now);
            }
            return record(request, slot, Status.CONFIRMED, store.lastId(), null, now, true);
        } finally {
            metrics.recordConfirmDbLatency(System.nanoTime() - startNanos);
        }
    }

    @Transactional
    public void failStalled(Command command) {
        long now = System.currentTimeMillis();
        LabSlot slot = store.findSlot(command.slotId());
        if (slot == null) {
            return;
        }
        Request request = lockRequest(command, now);
        if (request.status() == Status.PROCESSING) {
            // 与晚到确认竞争同一账本行。已经宣告失败的请求不能再确认。
            fail(request, slot, "PENDING_TIMEOUT", now);
        }
    }

    @Transactional
    public LabBooking cancel(long bookingId, long userId) {
        return changeBooking(bookingId, userId, Status.CANCELLED, System.currentTimeMillis());
    }

    @Transactional
    public LabBooking checkIn(long bookingId, long userId) {
        return changeBooking(bookingId, userId, Status.CHECKED_IN, System.currentTimeMillis());
    }

    @Transactional
    public void expire(long bookingId, long userId, long now) {
        changeBooking(bookingId, userId, Status.NO_SHOW, now);
    }

    /** 短事务批量认领到期 Outbox 事件，利用 MySQL 8 FOR UPDATE SKIP LOCKED 支持多实例并发发布。 */
    @Transactional
    public List<Event> claimDueOutbox(long now, long leaseUntil, int batchSize) {
        List<Event> events = store.lockDueEvents(now, batchSize);
        for (Event event : events) {
            store.leaseEvent(event.id(), leaseUntil);
        }
        return events;
    }

    private LabBooking changeBooking(long id, long userId, Status target, long now) {
        LabBooking found = store.booking(id);
        if (found == null || found.userId() != userId) {
            throw ApiProblem.missing("BOOKING_NOT_FOUND");
        }
        LabSlot slot = store.findSlot(found.slotId());
        if (slot == null) {
            throw ApiProblem.missing("SLOT_NOT_FOUND");
        }
        // 统一先锁账本、再锁预约记录、最后按条件更新时段余量，与 confirm() 无环形锁依赖。
        Request request = store.lockRequest(found.requestId());
        LabBooking current = store.lockBooking(id);
        if (current.status() == target || target == Status.NO_SHOW
                && (current.status() != Status.CONFIRMED || current.checkInDeadline() == null
                    || now < current.checkInDeadline())) {
            return current;
        }
        if (current.status() != Status.CONFIRMED) {
            throw ApiProblem.conflict("BOOKING_NOT_CONFIRMED");
        }
        long deadline = current.checkInDeadline() == null
                ? Math.min(slot.endsAt(), slot.startsAt() + slot.checkInGraceMs()) : current.checkInDeadline();
        if (target == Status.CHECKED_IN && (now < slot.startsAt() || now >= deadline)) {
            throw ApiProblem.conflict("CHECK_IN_WINDOW_CLOSED");
        }
        if (store.moveConfirmed(id, target) != 1) {
            throw new IllegalStateException("Locked booking did not match CONFIRMED");
        }
        if (target != Status.CHECKED_IN && store.increment(slot.id()) != 1) {
            throw new IllegalStateException("Cannot restore a slot with full quota");
        }
        record(request, slot, target, id, null, now, true);
        return new LabBooking(id, current.requestId(), current.slotId(), current.userId(),
                target, current.checkInDeadline());
    }

    private Request lockRequest(Command command, long now) {
        store.ensureRequest(command.requestId(), command.slotId(), command.userId(), now);
        Request request = store.lockRequest(command.requestId());
        if (request.slotId() != command.slotId() || request.userId() != command.userId()) {
            throw new IllegalStateException("Idempotency key scope mismatch");
        }
        return request;
    }

    private Request fail(Request request, LabSlot slot, String reason, long now) {
        return record(request, slot, Status.FAILED, null, reason, now, slot.mode() == Mode.HOT);
    }

    private Request record(Request request, LabSlot slot, Status status, Long bookingId,
                           String reason, long now, boolean publish) {
        store.updateRequest(request.requestId(), status, bookingId, reason, now);
        if (publish) {
            store.addEvent(request.requestId(), slot.id(), request.userId(), slot.mode(), status, now);
        }
        return new Request(request.requestId(), slot.id(), request.userId(), status, bookingId, reason, now);
    }
}

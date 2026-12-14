package com.campuslab.booking.flow;

import com.campuslab.booking.mapper.BookingMapper;
import com.campuslab.booking.entity.LabBooking;
import com.campuslab.booking.store.Models.Command;
import com.campuslab.booking.store.Models.Mode;
import com.campuslab.booking.store.Models.Request;
import com.campuslab.booking.entity.LabSlot;
import com.campuslab.booking.store.Models.Status;
import com.campuslab.booking.web.ApiProblem;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** MySQL 事务边界。普通请求直接调用此类，热门请求由消息消费者调用。 */
@Service
public class BookingTransactions {
    private final BookingMapper store;

    public BookingTransactions(BookingMapper store) {
        this.store = store;
    }

    @Transactional
    public Request confirm(Command command) {
        // 先锁时段再写带时段外键的账本，避免多个请求拿着共享外键锁同时升级。
        LabSlot slot = store.lockSlot(command.slotId());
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
        store.insertBooking(command.requestId(), slot.id(), command.userId(), deadline);
        return record(request, slot, Status.CONFIRMED, store.lastId(), null, now, true);
    }

    @Transactional
    public void failStalled(Command command) {
        long now = System.currentTimeMillis();
        LabSlot slot = store.lockSlot(command.slotId());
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

    private LabBooking changeBooking(long id, long userId, Status target, long now) {
        LabBooking found = store.booking(id);
        if (found == null || found.userId() != userId) {
            throw ApiProblem.missing("BOOKING_NOT_FOUND");
        }
        // 和确认使用相同的时段、账本、预约锁顺序，避免锁顺序反转。
        LabSlot slot = store.lockSlot(found.slotId());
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
        // 该方法已经查过同一行，直接用锁内字段构造回包。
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

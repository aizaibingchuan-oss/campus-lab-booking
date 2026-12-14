package com.campuslab.booking.flow;

import com.campuslab.booking.mapper.BookingMapper;
import com.campuslab.booking.store.Models.Command;
import com.campuslab.booking.store.Models.Mode;
import com.campuslab.booking.store.Models.Request;
import com.campuslab.booking.entity.LabSlot;
import com.campuslab.booking.store.Models.Status;
import com.campuslab.booking.web.ApiProblem;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** 统一预约入口。使用用户、时段和客户端幂等键生成稳定请求 ID。 */
@Service
public class ReservationService {
    private final SlotCatalog slots;
    private final BookingTransactions transactions;
    private final BookingMapper store;
    private final HotStock stock;
    private final RocketBooking messages;

    public ReservationService(SlotCatalog slots, BookingTransactions transactions, BookingMapper store,
                              HotStock stock, RocketBooking messages) {
        this.slots = slots;
        this.transactions = transactions;
        this.store = store;
        this.stock = stock;
        this.messages = messages;
    }

    public Receipt submit(long slotId, long userId, UUID idempotencyKey) {
        LabSlot slot = slots.get(slotId);
        long now = System.currentTimeMillis();
        if (slot.mode() == Mode.HOT && idempotencyKey == null) {
            throw new ApiProblem(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED");
        }
        String identity = userId + ":" + slotId + ":" + idempotencyKey;
        String requestId = idempotencyKey == null ? UUID.randomUUID().toString()
                : UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).toString();
        Command command = new Command(requestId, slotId, userId, now);
        if (slot.mode() == Mode.NORMAL) {
            return view(transactions.confirm(command));
        }
        try {
            HotStock.Receipt existing = stock.receipt(slotId, requestId);
            if (existing != null && existing.userId() == userId) {
                return hotView(slotId, requestId, existing.state());
            }
            if (!stock.ready(slotId)) {
                throw ApiProblem.unavailable("HOT_SLOT_NOT_WARM");
            }
        } catch (DataAccessException error) {
            throw ApiProblem.unavailable("HOT_STOCK_UNAVAILABLE");
        }
        if (!messages.isRunning()) {
            throw ApiProblem.unavailable("BOOKING_MQ_UNAVAILABLE");
        }
        return hotView(slotId, requestId, messages.submit(command));
    }

    public Receipt result(long slotId, long userId, String requestId) {
        Request durable = store.request(requestId);
        if (durable != null && durable.userId() == userId && durable.slotId() == slotId) {
            return view(durable);
        }
        if (durable != null || slots.get(slotId).mode() != Mode.HOT) {
            throw ApiProblem.missing("REQUEST_NOT_FOUND");
        }
        try {
            HotStock.Receipt held = stock.receipt(slotId, requestId);
            if (held != null && held.userId() == userId) {
                return hotView(slotId, requestId, held.state());
            }
        } catch (DataAccessException error) {
            throw ApiProblem.unavailable("RESERVATION_RESULT_TEMPORARILY_UNAVAILABLE");
        }
        throw ApiProblem.missing("REQUEST_NOT_FOUND");
    }

    public void warm(long slotId) {
        LabSlot slot = slots.get(slotId);
        if (slot.mode() != Mode.HOT || System.currentTimeMillis() >= slot.opensAt()) {
            throw ApiProblem.conflict("WARM_ONLY_BEFORE_HOT_SLOT_OPENS");
        }
        try {
            stock.warm(slot);
        } catch (DataAccessException error) {
            throw ApiProblem.unavailable("HOT_STOCK_UNAVAILABLE");
        }
    }

    private Receipt hotView(long slotId, String requestId, String state) {
        if ("NOT_WARM".equals(state)) {
            throw ApiProblem.unavailable("HOT_SLOT_NOT_WARM");
        }
        if ("PENDING".equals(state)) {
            return new Receipt(requestId, slotId, Status.PENDING, null, null);
        }
        if (state.startsWith("REJECTED:")) {
            return new Receipt(requestId, slotId, Status.FAILED, null, state.substring("REJECTED:".length()));
        }
        Request durable = store.request(requestId);
        if (durable == null) {
            throw ApiProblem.unavailable("RETRY_SAME_IDEMPOTENCY_KEY");
        }
        return view(durable);
    }

    private Receipt view(Request request) {
        return new Receipt(request.requestId(), request.slotId(), request.status(),
                request.bookingId(), request.reason());
    }

    public record Receipt(String requestId, long slotId, Status status, Long bookingId, String reason) {}
}

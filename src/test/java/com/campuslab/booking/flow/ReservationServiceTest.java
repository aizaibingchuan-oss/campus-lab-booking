package com.campuslab.booking.flow;

import com.campuslab.booking.entity.LabSlot;
import com.campuslab.booking.mapper.BookingMapper;
import com.campuslab.booking.observability.BookingMetrics;
import com.campuslab.booking.store.Models.Command;
import com.campuslab.booking.store.Models.Mode;
import com.campuslab.booking.store.Models.Request;
import com.campuslab.booking.store.Models.Status;
import com.campuslab.booking.web.ApiProblem;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReservationServiceTest {
    @Mock private SlotCatalog slots;
    @Mock private BookingTransactions transactions;
    @Mock private BookingMapper store;
    @Mock private HotStock stock;
    @Mock private RocketBooking messages;

    private ExperimentFaults faults;
    private SimpleMeterRegistry meterRegistry;
    private ReservationService service;

    @BeforeEach
    void setUp() {
        faults = new ExperimentFaults(true);
        meterRegistry = new SimpleMeterRegistry();
        service = new ReservationService(slots, transactions, store, stock, messages, faults,
                new BookingMetrics(meterRegistry));
    }

    @Test
    void hotSlotRequiresIdempotencyKey() {
        when(slots.get(10L)).thenReturn(hotSlot(10L));
        ApiProblem error = assertThrows(ApiProblem.class, () -> service.submit(10L, 1L, null));
        assertEquals(HttpStatus.BAD_REQUEST, error.status());
        assertEquals("IDEMPOTENCY_KEY_REQUIRED", error.getMessage());
        verify(messages, never()).submit(any());
    }

    @Test
    void hotSlotFastRejectsSoldOutWithoutTouchingRocketMq() {
        when(slots.get(10L)).thenReturn(hotSlot(10L));
        when(stock.precheck(eq(10L), anyString(), eq(7L), anyLong())).thenReturn("REJECTED:SOLD_OUT");

        ReservationService.Receipt receipt = service.submit(10L, 7L, UUID.randomUUID());

        assertEquals(Status.FAILED, receipt.status());
        assertEquals("SOLD_OUT", receipt.reason());
        assertEquals(1L, faults.counters().get("fastRejects"));
        verify(messages, never()).submit(any());
    }

    @Test
    void hotSlotFailsClosedWhenNotWarm() {
        when(slots.get(10L)).thenReturn(hotSlot(10L));
        when(stock.precheck(eq(10L), anyString(), eq(7L), anyLong())).thenReturn("NOT_WARM");

        ApiProblem error = assertThrows(ApiProblem.class, () -> service.submit(10L, 7L, UUID.randomUUID()));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, error.status());
        assertEquals("HOT_SLOT_NOT_WARM", error.getMessage());
        verify(messages, never()).submit(any());
    }

    @Test
    void hotSlotFailsClosedWhenRedisUnavailable() {
        when(slots.get(10L)).thenReturn(hotSlot(10L));
        when(stock.precheck(eq(10L), anyString(), eq(7L), anyLong()))
                .thenThrow(new QueryTimeoutException("Redis down"));

        ApiProblem error = assertThrows(ApiProblem.class, () -> service.submit(10L, 7L, UUID.randomUUID()));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, error.status());
        assertEquals("HOT_STOCK_UNAVAILABLE", error.getMessage());
        verify(messages, never()).submit(any());
        verify(transactions, never()).confirm(any());
    }

    @Test
    void hotSlotIdempotentHitReturnsPendingWithoutResendingHalfMessage() {
        when(slots.get(10L)).thenReturn(hotSlot(10L));
        when(stock.precheck(eq(10L), anyString(), eq(7L), anyLong())).thenReturn("PENDING");

        ReservationService.Receipt receipt = service.submit(10L, 7L, UUID.randomUUID());
        assertEquals(Status.PENDING, receipt.status());
        verify(messages, never()).submit(any());
    }

    @Test
    void hotSlotAllowedSubmitsTransactionalMessage() {
        when(slots.get(10L)).thenReturn(hotSlot(10L));
        when(stock.precheck(eq(10L), anyString(), eq(7L), anyLong())).thenReturn("ALLOW");
        when(messages.isRunning()).thenReturn(true);
        when(messages.submit(any(Command.class))).thenReturn("PENDING");

        ReservationService.Receipt receipt = service.submit(10L, 7L, UUID.randomUUID());
        assertEquals(Status.PENDING, receipt.status());
        verify(messages).submit(any(Command.class));
    }

    @Test
    void normalSlotRoutesDirectlyToMySqlTransaction() {
        LabSlot normal = new LabSlot(20L, 1L, Mode.NORMAL, 1000L, 2000L, 9_000_000_000_000L, 5, 60000L);
        when(slots.get(20L)).thenReturn(normal);
        when(transactions.confirm(any(Command.class))).thenAnswer(inv -> {
            Command cmd = inv.getArgument(0);
            return new Request(cmd.requestId(), 20L, 7L, Status.CONFIRMED, 99L, null, cmd.submittedAt());
        });

        ReservationService.Receipt receipt = service.submit(20L, 7L, UUID.randomUUID());
        assertEquals(Status.CONFIRMED, receipt.status());
        assertEquals(99L, receipt.bookingId());
        verify(stock, never()).precheck(anyLong(), anyString(), anyLong(), anyLong());
        verify(messages, never()).submit(any());
    }

    private static LabSlot hotSlot(long id) {
        return new LabSlot(id, 1L, Mode.HOT, 1000L, 2000L, 9_000_000_000_000L, 20, 60000L);
    }
}

package com.campuslab.booking.flow;

import com.campuslab.booking.entity.LabBooking;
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
import org.springframework.dao.DuplicateKeyException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BookingTransactionsTest {
    @Mock private BookingMapper store;

    private BookingTransactions transactions;

    @BeforeEach
    void setUp() {
        transactions = new BookingTransactions(store, new BookingMetrics(new SimpleMeterRegistry()));
    }

    @Test
    void confirmReturnsExistingReceiptOnIdempotentReplay() {
        long now = System.currentTimeMillis();
        LabSlot slot = new LabSlot(1L, 1L, Mode.HOT, now - 10_000, now, now + 60_000, 10, 30_000);
        Request existing = new Request("req-1", 1L, 42L, Status.CONFIRMED, 88L, null, now);

        when(store.findSlot(1L)).thenReturn(slot);
        when(store.lockRequest("req-1")).thenReturn(existing);

        Request result = transactions.confirm(new Command("req-1", 1L, 42L, now));

        assertEquals(Status.CONFIRMED, result.status());
        assertEquals(88L, result.bookingId());
        verify(store, never()).decrement(anyLong());
        verify(store, never()).insertBooking(any(), anyLong(), anyLong(), anyLong());
    }

    @Test
    void confirmCompensatesQuotaWhenUniqueActiveBookingViolated() {
        long now = System.currentTimeMillis();
        LabSlot slot = new LabSlot(1L, 1L, Mode.NORMAL, now - 10_000, now, now + 60_000, 10, 30_000);
        Request processing = new Request("req-dup", 1L, 42L, Status.PROCESSING, null, null, now);

        when(store.findSlot(1L)).thenReturn(slot);
        when(store.lockRequest("req-dup")).thenReturn(processing);
        when(store.hasActive(1L, 42L)).thenReturn(0);
        when(store.decrement(1L)).thenReturn(1);
        when(store.insertBooking(eq("req-dup"), eq(1L), eq(42L), anyLong()))
                .thenThrow(new DuplicateKeyException("Duplicate entry for uk_active_booking"));

        Request result = transactions.confirm(new Command("req-dup", 1L, 42L, now));

        assertEquals(Status.FAILED, result.status());
        assertEquals("ALREADY_BOOKED", result.reason());
        verify(store).increment(1L);
    }

    @Test
    void confirmReturnsSoldOutWhenRemainQuotaZero() {
        long now = System.currentTimeMillis();
        LabSlot slot = new LabSlot(1L, 1L, Mode.NORMAL, now - 10_000, now, now + 60_000, 1, 30_000);
        Request processing = new Request("req-2", 1L, 43L, Status.PROCESSING, null, null, now);

        when(store.findSlot(1L)).thenReturn(slot);
        when(store.lockRequest("req-2")).thenReturn(processing);
        when(store.hasActive(1L, 43L)).thenReturn(0);
        when(store.decrement(1L)).thenReturn(0);

        Request result = transactions.confirm(new Command("req-2", 1L, 43L, now));

        assertEquals(Status.FAILED, result.status());
        assertEquals("SOLD_OUT", result.reason());
        verify(store, never()).insertBooking(any(), anyLong(), anyLong(), anyLong());
    }

    @Test
    void cancelRestoresQuotaAndAppendsOutboxEvent() {
        long now = System.currentTimeMillis();
        LabSlot slot = new LabSlot(1L, 1L, Mode.HOT, now - 10_000, now, now + 60_000, 10, 30_000);
        LabBooking booking = new LabBooking(55L, "req-55", 1L, 42L, Status.CONFIRMED, now + 30_000);
        Request request = new Request("req-55", 1L, 42L, Status.CONFIRMED, 55L, null, now);

        when(store.booking(55L)).thenReturn(booking);
        when(store.findSlot(1L)).thenReturn(slot);
        when(store.lockRequest("req-55")).thenReturn(request);
        when(store.lockBooking(55L)).thenReturn(booking);
        when(store.moveConfirmed(55L, Status.CANCELLED)).thenReturn(1);
        when(store.increment(1L)).thenReturn(1);

        LabBooking cancelled = transactions.cancel(55L, 42L);

        assertEquals(Status.CANCELLED, cancelled.status());
        verify(store).increment(1L);
        verify(store).addEvent(eq("req-55"), eq(1L), eq(42L), eq(Mode.HOT), eq(Status.CANCELLED), anyLong());
    }

    @Test
    void checkInBeforeStartThrowsWindowClosed() {
        long now = System.currentTimeMillis();
        LabSlot slot = new LabSlot(1L, 1L, Mode.NORMAL, now - 10_000, now + 60_000, now + 120_000, 10, 30_000);
        LabBooking booking = new LabBooking(56L, "req-56", 1L, 42L, Status.CONFIRMED, now + 90_000);
        Request request = new Request("req-56", 1L, 42L, Status.CONFIRMED, 56L, null, now);

        when(store.booking(56L)).thenReturn(booking);
        when(store.findSlot(1L)).thenReturn(slot);
        when(store.lockRequest("req-56")).thenReturn(request);
        when(store.lockBooking(56L)).thenReturn(booking);

        ApiProblem error = assertThrows(ApiProblem.class, () -> transactions.checkIn(56L, 42L));
        assertEquals("CHECK_IN_WINDOW_CLOSED", error.getMessage());
    }
}

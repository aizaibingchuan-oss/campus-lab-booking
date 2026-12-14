package com.campuslab.booking.flow;

import com.campuslab.booking.mapper.BookingMapper;
import com.campuslab.booking.observability.BookingMetrics;
import com.campuslab.booking.store.Models.Event;
import com.campuslab.booking.store.Models.Mode;
import com.campuslab.booking.store.Models.Status;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BookingJobsTest {
    @Mock private BookingMapper store;
    @Mock private BookingTransactions transactions;
    @Mock private HotStock stock;
    @Mock private SlotCatalog slots;
    @Mock private RocketBooking messages;

    private SimpleMeterRegistry registry;
    private BookingJobs jobs;

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        jobs = new BookingJobs(store, transactions, stock, slots, messages,
                new ExperimentFaults(false), new BookingMetrics(registry),
                120_000L, 4, 15_000L, 50);
    }

    @Test
    void publishOutboxClaimsAndMarksPublished() throws Exception {
        Event event = new Event(100L, "req-100", 5L, 7L, Mode.HOT, Status.CONFIRMED);
        when(transactions.claimDueOutbox(anyLong(), anyLong(), eq(50))).thenReturn(List.of(event));

        jobs.publishOutbox();

        verify(messages).publish(event);
        verify(store).markPublished(eq(100L), anyLong());
    }

    @Test
    void publishOutboxPostponesAndTracksDeadTransitionOnError() throws Exception {
        Event event = new Event(101L, "req-101", 5L, 7L, Mode.HOT, Status.CANCELLED);
        when(transactions.claimDueOutbox(anyLong(), anyLong(), eq(50))).thenReturn(List.of(event));
        doThrow(new IllegalStateException("broker timeout")).when(messages).publish(event);
        when(store.countDeadOutbox()).thenReturn(0L, 1L);

        jobs.publishOutbox();

        verify(store).postponeOrDead(eq(101L), anyLong(), eq(4), anyString());
        assertEquals(1.0, registry.get("booking_outbox_dead_total").counter().count());
    }
}

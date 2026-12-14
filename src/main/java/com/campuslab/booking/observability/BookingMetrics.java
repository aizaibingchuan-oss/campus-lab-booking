package com.campuslab.booking.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** 统一业务可观测埋点，通过 Actuator + Prometheus 暴露预约、MQ、Outbox、限流与缓存指标。 */
@Component
public class BookingMetrics {
    private final MeterRegistry registry;

    public BookingMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void recordRequest(String mode, String outcome) {
        Counter.builder("booking_requests_total")
                .description("Total booking submit requests by mode and outcome")
                .tag("mode", mode)
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    public void recordHotFastReject(String reason) {
        Counter.builder("booking_hot_fast_reject_total")
                .description("Hot booking requests fast-rejected before RocketMQ half-message")
                .tag("reason", reason)
                .register(registry)
                .increment();
    }

    public void recordSubmitLatency(String mode, long durationNanos) {
        Timer.builder("booking_submit_latency")
                .description("End-to-end HTTP submit latency by slot mode")
                .tag("mode", mode)
                .publishPercentileHistogram()
                .register(registry)
                .record(durationNanos, TimeUnit.NANOSECONDS);
    }

    public void recordConfirmDbLatency(long durationNanos) {
        Timer.builder("booking_confirm_db_latency")
                .description("MySQL transaction confirm latency")
                .publishPercentileHistogram()
                .register(registry)
                .record(durationNanos, TimeUnit.NANOSECONDS);
    }

    public void recordTxCheck(String state) {
        Counter.builder("booking_mq_tx_check_total")
                .description("RocketMQ broker transaction checkback outcomes")
                .tag("state", state)
                .register(registry)
                .increment();
    }

    public void recordDlq(String topic, String errorType) {
        Counter.builder("booking_mq_dlq_total")
                .description("Messages persisted to dead-letter table")
                .tag("topic", topic)
                .tag("error_type", errorType)
                .register(registry)
                .increment();
    }

    public void recordOutboxDead() {
        Counter.builder("booking_outbox_dead_total")
                .description("Outbox events transitioned to DEAD after max retries")
                .register(registry)
                .increment();
    }

    public void recordRateLimitRejected(String resource) {
        Counter.builder("booking_ratelimit_rejected_total")
                .description("Requests rejected by Redis Lua token bucket rate limiter")
                .tag("resource", resource)
                .register(registry)
                .increment();
    }

    public void recordCacheEvent(String type) {
        Counter.builder("booking_cache_events_total")
                .description("Device cache events (hit, empty_hit, db_read, redis_error)")
                .tag("type", type)
                .register(registry)
                .increment();
    }

    public void registerOutboxGauges(Supplier<Number> pendingSupplier, Supplier<Number> deadSupplier) {
        Gauge.builder("booking_outbox_pending", pendingSupplier)
                .description("Current unpublished PENDING outbox events")
                .register(registry);
        Gauge.builder("booking_outbox_dead", deadSupplier)
                .description("Current DEAD outbox events awaiting manual replay")
                .register(registry);
    }
}

package com.campuslab.booking.flow;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/** 仅本地实验开启。开关绑定时段且只触发一次，便于稳定复现并观察实际 MQ 重试。 */
@Component
public class ExperimentFaults {
    public enum Fault { TRANSACTION_UNKNOWN, ABANDON_PREHOLD, CONSUMER_RETRY, OUTBOX_FAIL, REPUBLISH_RELEASE }

    private final boolean enabled;
    private final Set<Trigger> armed = ConcurrentHashMap.newKeySet();
    private final LongAdder committedChecks = new LongAdder();
    private final LongAdder commandRedeliveries = new LongAdder();
    private final LongAdder repeatedReleases = new LongAdder();

    public ExperimentFaults(@Value("${lab.experiments}") boolean enabled) {
        this.enabled = enabled;
    }

    public void arm(long slotId, Fault fault) {
        if (enabled) {
            armed.add(new Trigger(slotId, fault));
        }
    }

    boolean take(long slotId, Fault fault) {
        return enabled && armed.remove(new Trigger(slotId, fault));
    }

    void committedCheck() { committedChecks.increment(); }
    void redelivery() { commandRedeliveries.increment(); }
    void repeatedRelease() { repeatedReleases.increment(); }

    public Map<String, Long> counters() {
        return Map.of("committedChecks", committedChecks.sum(),
                "commandRedeliveries", commandRedeliveries.sum(),
                "repeatedReleases", repeatedReleases.sum());
    }

    private record Trigger(long slotId, Fault fault) {}
}

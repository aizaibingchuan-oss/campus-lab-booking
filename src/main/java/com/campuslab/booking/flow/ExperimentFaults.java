package com.campuslab.booking.flow;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/** 实验故障注入器（仅在 lab.experiments=true 时生效），用于稳定复现 MQ 回查、重试、Outbox 失败与死信场景。 */
@Component
public class ExperimentFaults {
    public enum Fault {
        TRANSACTION_UNKNOWN,
        ABANDON_PREHOLD,
        CONSUMER_RETRY,
        OUTBOX_FAIL,
        REPUBLISH_RELEASE,
        OUTBOX_DEAD
    }

    private final boolean enabled;
    private final Set<Trigger> armed = ConcurrentHashMap.newKeySet();
    private final LongAdder committedChecks = new LongAdder();
    private final LongAdder commandRedeliveries = new LongAdder();
    private final LongAdder repeatedReleases = new LongAdder();
    private final LongAdder fastRejects = new LongAdder();

    public ExperimentFaults(@Value("${lab.experiments:false}") boolean enabled) {
        this.enabled = enabled;
    }

    public void arm(long slotId, Fault fault) {
        if (enabled) {
            armed.add(new Trigger(slotId, fault));
        }
    }

    public void disarm(long slotId, Fault fault) {
        armed.remove(new Trigger(slotId, fault));
    }

    boolean isArmed(long slotId, Fault fault) {
        return enabled && armed.contains(new Trigger(slotId, fault));
    }

    boolean take(long slotId, Fault fault) {
        return enabled && armed.remove(new Trigger(slotId, fault));
    }

    void committedCheck() { committedChecks.increment(); }
    void redelivery() { commandRedeliveries.increment(); }
    void repeatedRelease() { repeatedReleases.increment(); }
    void fastReject() { fastRejects.increment(); }

    public Map<String, Long> counters() {
        return Map.of(
                "committedChecks", committedChecks.sum(),
                "commandRedeliveries", commandRedeliveries.sum(),
                "repeatedReleases", repeatedReleases.sum(),
                "fastRejects", fastRejects.sum()
        );
    }

    private record Trigger(long slotId, Fault fault) {}
}

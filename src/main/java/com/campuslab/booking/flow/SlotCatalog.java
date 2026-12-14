package com.campuslab.booking.flow;

import com.campuslab.booking.mapper.BookingMapper;
import com.campuslab.booking.mapper.DeviceMapper;
import com.campuslab.booking.store.Models.Mode;
import com.campuslab.booking.entity.LabSlot;
import com.campuslab.booking.web.ApiProblem;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 时段配置创建后固定。单实例在内存中保留路由索引，秒杀入口按 ID 找配置。 */
@Service
public class SlotCatalog {
    private final BookingMapper store;
    private final DeviceMapper devices;
    private final ApplicationEventPublisher events;
    private final Map<Long, LabSlot> routes = new ConcurrentHashMap<>();

    public SlotCatalog(BookingMapper store, DeviceMapper devices, ApplicationEventPublisher events) {
        this.store = store;
        this.devices = devices;
        this.events = events;
    }

    @EventListener(ApplicationReadyEvent.class)
    void loadRoutes() {
        store.allSlots().forEach(slot -> routes.put(slot.id(), slot));
    }

    @Transactional
    public LabSlot create(long deviceId, Mode mode, long opensAt, long startsAt, long endsAt,
                       int capacity, long graceMs) {
        if (opensAt > startsAt || startsAt >= endsAt || endsAt <= System.currentTimeMillis()) {
            throw new ApiProblem(HttpStatus.BAD_REQUEST, "INVALID_SLOT_TIMES");
        }
        // 先锁设备，在并发建时段时串行校验同一设备的冲突。
        if (devices.lockId(deviceId) == null) {
            throw ApiProblem.missing("DEVICE_NOT_FOUND");
        }
        if (store.overlaps(deviceId, startsAt, endsAt) > 0) {
            throw ApiProblem.conflict("OVERLAPPING_SLOT");
        }
        store.insertSlot(deviceId, mode, opensAt, startsAt, endsAt, capacity, graceMs);
        LabSlot slot = store.findSlot(store.lastId());
        events.publishEvent(slot);
        return slot;
    }

    @TransactionalEventListener
    void indexCommittedSlot(LabSlot slot) {
        routes.put(slot.id(), slot);
    }

    public LabSlot get(long slotId) {
        LabSlot slot = routes.get(slotId);
        if (slot == null) {
            throw ApiProblem.missing("SLOT_NOT_FOUND");
        }
        return slot;
    }

    public List<LabSlot> forDevice(long deviceId) {
        return routes.values().stream().filter(slot -> slot.deviceId() == deviceId)
                .sorted(Comparator.comparingLong(LabSlot::startsAt)).toList();
    }

    public List<LabSlot> hotSlots() {
        return routes.values().stream().filter(slot -> slot.mode() == Mode.HOT).toList();
    }
}

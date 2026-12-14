package com.campuslab.booking.flow;

import com.campuslab.booking.entity.LabSlot;
import com.campuslab.booking.mapper.BookingMapper;
import com.campuslab.booking.mapper.DeviceMapper;
import com.campuslab.booking.store.Models.Mode;
import com.campuslab.booking.web.ApiProblem;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 时段配置目录（创建后配置不可变）。
 * 本地 Map 做热路径 O(1) 缓存，未命中时自动回源 MySQL（Read-Through），支持多实例水平扩展。
 */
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
        // 锁定目标设备记录，串行校验同设备时段重叠，避免并发写入冲突。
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

    /** 优先命中本地缓存；跨实例新建时段未命中时自动回源 MySQL 并回填缓存。 */
    public LabSlot get(long slotId) {
        LabSlot cached = routes.get(slotId);
        if (cached != null) {
            return cached;
        }
        LabSlot loaded = store.findSlot(slotId);
        if (loaded == null) {
            throw ApiProblem.missing("SLOT_NOT_FOUND");
        }
        routes.put(loaded.id(), loaded);
        return loaded;
    }

    /** 列表查询直接走数据库索引，确保多实例视图实时一致。 */
    public List<LabSlot> forDevice(long deviceId) {
        return store.slotsByDevice(deviceId);
    }

    /** 查询处于补偿窗口内的活跃热门时段，避免多实例下遗漏其他节点新建的热时段。 */
    public List<LabSlot> activeHotSlots(long now, long minEndsAt) {
        return store.activeHotSlots(now, minEndsAt);
    }
}

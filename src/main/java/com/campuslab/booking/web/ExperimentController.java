package com.campuslab.booking.web;

import com.campuslab.booking.cache.DeviceCache;
import com.campuslab.booking.flow.ExperimentFaults;
import com.campuslab.booking.flow.HotStock;
import com.campuslab.booking.flow.SlotCatalog;
import com.campuslab.booking.mapper.BookingMapper;
import com.campuslab.booking.store.Models.Mode;
import com.campuslab.booking.store.Models.Quota;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** 实验与压测观测路由：仅在 lab.experiments=true 时开启，并受管理员权限保护。 */
@RestController
@RequestMapping("/api/admin/experiments")
@ConditionalOnProperty(name = "lab.experiments", havingValue = "true")
@SecurityRequirement(name = "bearerAuth")
public class ExperimentController {
    private final SlotCatalog slots;
    private final BookingMapper store;
    private final HotStock hot;
    private final DeviceCache cache;
    private final ExperimentFaults faults;

    public ExperimentController(SlotCatalog slots, BookingMapper store, HotStock hot, DeviceCache cache,
                                ExperimentFaults faults) {
        this.slots = slots;
        this.store = store;
        this.hot = hot;
        this.cache = cache;
        this.faults = faults;
    }

    @GetMapping("/cache")
    Map<String, Long> cacheCounters() {
        return cache.counters();
    }

    @GetMapping("/mq")
    Map<String, Long> mqCounters() {
        return faults.counters();
    }

    @GetMapping("/slots/{slot}")
    SlotStats stats(@PathVariable long slot) {
        Mode mode = slots.get(slot).mode();
        Quota quota = store.quota(slot);
        Integer redisRemaining;
        try {
            redisRemaining = mode == Mode.HOT ? hot.remaining(slot) : null;
        } catch (DataAccessException error) {
            throw ApiProblem.unavailable("HOT_STOCK_RECONNECTING");
        }
        return new SlotStats(quota.capacity(), quota.remainQuota(),
                redisRemaining, store.countActive(slot),
                store.countBookings(slot), store.countRequests(slot), store.publishRetries(slot),
                store.unpublished(slot));
    }

    @PostMapping("/slots/{slot}/faults/{fault}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void arm(@PathVariable long slot, @PathVariable ExperimentFaults.Fault fault) {
        slots.get(slot);
        faults.arm(slot, fault);
    }

    @DeleteMapping("/slots/{slot}/faults/{fault}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void disarm(@PathVariable long slot, @PathVariable ExperimentFaults.Fault fault) {
        faults.disarm(slot, fault);
    }

    record SlotStats(int capacity, int mysqlRemaining, Integer redisRemaining, int activeBookings,
                     int bookingRows, int requestRows, int publishRetries, int unpublishedEvents) {}
}

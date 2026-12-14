package com.campuslab.booking.flow;

import com.campuslab.booking.entity.LabSlot;
import com.campuslab.booking.mapper.BookingMapper;
import com.campuslab.booking.store.Models.ActiveBuyer;
import com.campuslab.booking.store.Models.Mode;
import com.campuslab.booking.store.Models.Quota;
import com.campuslab.booking.store.Models.ReconcileReport;
import com.campuslab.booking.web.ApiProblem;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

import java.util.List;

/** 热门时段 Redis 与 MySQL 一致性对账及安全修复服务。 */
@Service
public class HotReconcileService {
    private final SlotCatalog slots;
    private final BookingMapper store;
    private final HotStock stock;

    public HotReconcileService(SlotCatalog slots, BookingMapper store, HotStock stock) {
        this.slots = slots;
        this.store = store;
        this.stock = stock;
    }

    /** 核对热门时段的 MySQL 权威余量/活跃预约数 与 Redis 余量/买家集合/在途预占数。 */
    public ReconcileReport inspect(long slotId) {
        LabSlot slot = slots.get(slotId);
        if (slot.mode() != Mode.HOT) {
            throw ApiProblem.conflict("RECONCILE_ONLY_FOR_HOT_SLOT");
        }
        Quota quota = store.quota(slotId);
        int mysqlActive = store.countActive(slotId);
        Integer redisRemaining;
        int redisBuyers;
        int redisPending;
        try {
            redisRemaining = stock.remaining(slotId);
            redisBuyers = stock.buyerCount(slotId);
            redisPending = stock.pendingCount(slotId);
        } catch (DataAccessException error) {
            throw ApiProblem.unavailable("HOT_STOCK_UNAVAILABLE");
        }

        if (redisRemaining == null) {
            return new ReconcileReport(slotId, false, quota.capacity(), quota.remainQuota(),
                    null, mysqlActive, redisBuyers, redisPending, "REDIS_SNAPSHOT_MISSING");
        }
        boolean dbSelfConsistent = (quota.remainQuota() + mysqlActive == quota.capacity());
        boolean stockMatched = (redisRemaining + redisPending == quota.remainQuota());
        boolean buyersMatched = (redisBuyers == mysqlActive + redisPending);
        boolean consistent = dbSelfConsistent && stockMatched && buyersMatched;
        String summary;
        if (consistent) {
            summary = redisPending == 0 ? "CONSISTENT" : "CONSISTENT_WITH_INFLIGHT_PENDING";
        } else if (!dbSelfConsistent) {
            summary = "MYSQL_QUOTA_INVARIANT_BROKEN";
        } else {
            summary = "REDIS_MYSQL_DRIFT";
        }
        return new ReconcileReport(slotId, consistent, quota.capacity(), quota.remainQuota(),
                redisRemaining, mysqlActive, redisBuyers, redisPending, summary);
    }

    /** 以 MySQL 权威账本重建 Redis 热库存与买家集合；若仍有在途 PENDING 预占则默认拒绝，需 force=true 强制覆盖。 */
    public ReconcileReport repair(long slotId, boolean force) {
        LabSlot slot = slots.get(slotId);
        if (slot.mode() != Mode.HOT) {
            throw ApiProblem.conflict("RECONCILE_ONLY_FOR_HOT_SLOT");
        }
        try {
            int pending = stock.pendingCount(slotId);
            if (pending > 0 && !force) {
                throw ApiProblem.conflict("INFLIGHT_PENDING_EXISTS");
            }
            Quota quota = store.quota(slotId);
            List<ActiveBuyer> activeBuyers = store.activeBuyers(slotId);
            stock.rebuildFromDb(slot, quota.remainQuota(), activeBuyers);
            return inspect(slotId);
        } catch (DataAccessException error) {
            throw ApiProblem.unavailable("HOT_STOCK_UNAVAILABLE");
        }
    }
}

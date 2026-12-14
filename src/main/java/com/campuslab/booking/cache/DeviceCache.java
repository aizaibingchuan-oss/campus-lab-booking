package com.campuslab.booking.cache;

import com.campuslab.booking.entity.LabDevice;
import com.campuslab.booking.observability.BookingMetrics;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

/**
 * 设备详情缓存：
 * 1. 防穿透：查无此设备写入短期空值（15s + 随机抖动）；
 * 2. 防雪崩：正常缓存 TTL 叠加随机抖动（120s + 0~30s）；
 * 3. 防击穿：按 deviceId 细粒度单飞互斥重建（Double-Check），避免热点过期瞬间打穿 MySQL；
 * 4. 一致性：通过 @TransactionalEventListener(AFTER_COMMIT) 在事务提交后精准删缓存；
 * 5. 高可用：Redis 异常时静默降级回源 MySQL。
 */
@Component
public class DeviceCache {
    private static final Logger LOG = LoggerFactory.getLogger(DeviceCache.class);
    private static final long DETAIL_BASE_SECONDS = 120;
    private static final long DETAIL_JITTER_SECONDS = 30;
    private static final long MISSING_BASE_SECONDS = 15;
    private static final long MISSING_JITTER_SECONDS = 5;
    private static final String MISSING_VALUE = "";

    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final BookingMetrics metrics;
    private final ConcurrentHashMap<Long, Object> singleflightLocks = new ConcurrentHashMap<>();
    private final LongAdder hits = new LongAdder();
    private final LongAdder emptyHits = new LongAdder();
    private final LongAdder databaseReads = new LongAdder();
    private final LongAdder redisErrors = new LongAdder();

    public DeviceCache(StringRedisTemplate redis, ObjectMapper json, BookingMetrics metrics) {
        this.redis = redis;
        this.json = json;
        this.metrics = metrics;
    }

    public LabDevice getOrLoad(long id, Supplier<LabDevice> loadFromDatabase) {
        String key = key(id);
        CacheLookup first = readCache(id, key);
        if (first.resolved) {
            return first.device;
        }
        if (first.redisFailed) {
            return readFromDatabase(loadFromDatabase);
        }

        // 细粒度单飞锁：同一设备热点缓存过期时，仅放行一个线程回源重建，其余并发线程二次检查缓存即可命中。
        Object lock = singleflightLocks.computeIfAbsent(id, k -> new Object());
        try {
            synchronized (lock) {
                CacheLookup second = readCache(id, key);
                if (second.resolved) {
                    return second.device;
                }
                if (second.redisFailed) {
                    return readFromDatabase(loadFromDatabase);
                }

                LOG.debug("设备详情回源 MySQL，设备 {}", id);
                LabDevice device = readFromDatabase(loadFromDatabase);
                try {
                    String value = device == null ? MISSING_VALUE : json.writeValueAsString(device);
                    Duration ttl = device == null ? jitteredMissingTtl() : jitteredDetailTtl();
                    redis.opsForValue().set(key, value, ttl);
                } catch (DataAccessException | JsonProcessingException error) {
                    recordRedisError();
                    LOG.debug("设备详情缓存回填失败，设备 {}", id, error);
                }
                return device;
            }
        } finally {
            singleflightLocks.remove(id, lock);
        }
    }

    /** 写事务成功提交后才清缓存，回滚时保留原来的缓存。 */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void evict(DeviceChanged event) {
        try {
            redis.delete(key(event.id()));
            LOG.debug("设备写入已提交，设备详情缓存已失效，设备 {}", event.id());
        } catch (DataAccessException error) {
            recordRedisError();
            LOG.warn("设备 {} 缓存删除失败，等待 TTL 到期", event.id(), error);
        }
    }

    public Map<String, Long> counters() {
        return Map.of("hits", hits.sum(), "emptyHits", emptyHits.sum(),
                "databaseReads", databaseReads.sum(), "redisErrors", redisErrors.sum());
    }

    private CacheLookup readCache(long id, String key) {
        try {
            String cached = redis.opsForValue().get(key);
            if (MISSING_VALUE.equals(cached)) {
                emptyHits.increment();
                metrics.recordCacheEvent("empty_hit");
                return CacheLookup.resolved(null);
            }
            if (cached != null) {
                LabDevice device = json.readValue(cached, LabDevice.class);
                if (device != null && Objects.equals(device.getId(), id)) {
                    hits.increment();
                    metrics.recordCacheEvent("hit");
                    return CacheLookup.resolved(device);
                }
            }
            return CacheLookup.miss();
        } catch (DataAccessException error) {
            LOG.debug("设备详情缓存读取失败，降级直查 MySQL，设备 {}", id, error);
            recordRedisError();
            return CacheLookup.redisFailure();
        } catch (JsonProcessingException error) {
            recordRedisError();
            LOG.debug("设备详情缓存 JSON 解析失败，重新回源，设备 {}", id, error);
            return CacheLookup.miss();
        }
    }

    private LabDevice readFromDatabase(Supplier<LabDevice> loadFromDatabase) {
        databaseReads.increment();
        metrics.recordCacheEvent("db_read");
        return loadFromDatabase.get();
    }

    private void recordRedisError() {
        redisErrors.increment();
        metrics.recordCacheEvent("redis_error");
    }

    private static Duration jitteredDetailTtl() {
        return Duration.ofSeconds(DETAIL_BASE_SECONDS + ThreadLocalRandom.current().nextLong(DETAIL_JITTER_SECONDS + 1));
    }

    private static Duration jitteredMissingTtl() {
        return Duration.ofSeconds(MISSING_BASE_SECONDS + ThreadLocalRandom.current().nextLong(MISSING_JITTER_SECONDS + 1));
    }

    public static String key(long id) {
        return "lab:booking:device:detail:" + id;
    }

    private record CacheLookup(boolean resolved, boolean redisFailed, LabDevice device) {
        static CacheLookup resolved(LabDevice device) { return new CacheLookup(true, false, device); }
        static CacheLookup miss() { return new CacheLookup(false, false, null); }
        static CacheLookup redisFailure() { return new CacheLookup(false, true, null); }
    }

    public record DeviceChanged(long id) {}
}

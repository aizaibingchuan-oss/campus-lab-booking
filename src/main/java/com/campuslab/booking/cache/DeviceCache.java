package com.campuslab.booking.cache;

import com.campuslab.booking.entity.LabDevice;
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
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

/** 设备详情缓存。Redis 保存设备 JSON，也用短期空值记录查无此设备。 */
@Component
public class DeviceCache {
    private static final Logger LOG = LoggerFactory.getLogger(DeviceCache.class);
    private static final Duration DETAIL_TTL = Duration.ofMinutes(2);
    private static final Duration MISSING_TTL = Duration.ofSeconds(15);
    private static final String MISSING_VALUE = "";

    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final LongAdder hits = new LongAdder();
    private final LongAdder emptyHits = new LongAdder();
    private final LongAdder databaseReads = new LongAdder();
    private final LongAdder redisErrors = new LongAdder();

    public DeviceCache(StringRedisTemplate redis, ObjectMapper json) {
        this.redis = redis;
        this.json = json;
    }

    public LabDevice getOrLoad(long id, Supplier<LabDevice> loadFromDatabase) {
        String key = key(id);
        try {
            String cached = redis.opsForValue().get(key);
            // Redis 里有这个 key，空字符串表示 MySQL 最近确认过设备不存在。
            if (MISSING_VALUE.equals(cached)) {
                emptyHits.increment();
                LOG.debug("设备详情缓存空值命中，设备 {}", id);
                return null;
            }
            if (cached != null) {
                // 命中后把 JSON 转回 Java 对象，直接返回给 Service。
                LabDevice device = json.readValue(cached, LabDevice.class);
                if (device != null && Objects.equals(device.getId(), id)) {
                    hits.increment();
                    LOG.debug("设备详情缓存命中，设备 {}", id);
                    return device;
                }
            }
        } catch (DataAccessException error) {
            // Redis 连不上时仍可查数据库，本次也跳过回填。
            LOG.debug("设备详情缓存读取失败，改查 MySQL，设备 {}", id, error);
            redisErrors.increment();
            return readFromDatabase(loadFromDatabase);
        } catch (JsonProcessingException error) {
            redisErrors.increment();
            // 缓存内容解析失败时重新查库，用实际查询结果覆盖旧值。
            LOG.debug("设备详情缓存 JSON 无法解析，设备 {}", id, error);
        }

        LOG.debug("设备详情回源 MySQL，设备 {}", id);
        LabDevice device = readFromDatabase(loadFromDatabase);
        try {
            // 查无此设备也回填，但用更短的 TTL，便于很快重新确认。
            String value = device == null ? MISSING_VALUE : json.writeValueAsString(device);
            Duration ttl = device == null ? MISSING_TTL : DETAIL_TTL;
            redis.opsForValue().set(key, value, ttl);
        } catch (DataAccessException | JsonProcessingException error) {
            redisErrors.increment();
            LOG.debug("设备详情缓存回填失败，设备 {}", id, error);
        }
        return device;
    }

    /** 写事务成功提交后才清缓存，回滚时保留原来的缓存。 */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void evict(DeviceChanged event) {
        try {
            redis.delete(key(event.id()));
            LOG.debug("设备写入已提交，设备详情缓存已失效，设备 {}", event.id());
        } catch (DataAccessException error) {
            redisErrors.increment();
            LOG.warn("设备 {} 缓存删除失败，等待 TTL 到期", event.id(), error);
        }
    }

    public Map<String, Long> counters() {
        return Map.of("hits", hits.sum(), "emptyHits", emptyHits.sum(),
                "databaseReads", databaseReads.sum(), "redisErrors", redisErrors.sum());
    }

    private LabDevice readFromDatabase(Supplier<LabDevice> loadFromDatabase) {
        databaseReads.increment();
        return loadFromDatabase.get();
    }

    private String key(long id) {
        return "lab:practice:device:detail:" + id;
    }

    public record DeviceChanged(long id) {
    }
}

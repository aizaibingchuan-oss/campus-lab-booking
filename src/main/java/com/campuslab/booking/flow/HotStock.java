package com.campuslab.booking.flow;

import com.campuslab.booking.entity.LabSlot;
import com.campuslab.booking.store.Models.ActiveBuyer;
import com.campuslab.booking.store.Models.Command;
import com.campuslab.booking.store.Models.Event;
import com.campuslab.booking.web.ApiProblem;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Redis 热门时段预占存储。使用 {slotId} Hash Tag 确保同脚本多键落入 Redis Cluster 同一槽位。 */
@Component
public class HotStock {
    private static final Duration RETENTION = Duration.ofDays(2);
    private final DefaultRedisScript<Long> warmScript = script("warm", Long.class);
    private final DefaultRedisScript<String> precheckScript = script("precheck", String.class);
    private final DefaultRedisScript<String> reserveScript = script("reserve", String.class);
    private final DefaultRedisScript<Long> applyScript = script("apply-result", Long.class);
    private final StringRedisTemplate redis;

    public HotStock(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void warm(LabSlot slot) {
        String prefix = prefix(slot.id());
        Long outcome = redis.execute(warmScript, List.of(prefix + "meta", prefix + "remaining"),
                Long.toString(slot.opensAt()), Long.toString(slot.endsAt()), Integer.toString(slot.capacity()),
                Long.toString(slot.endsAt() + RETENTION.toMillis()));
        if (outcome == null || outcome == -1L) {
            throw ApiProblem.unavailable("HOT_STOCK_UNAVAILABLE");
        }
    }

    /** 发 RocketMQ 半消息前的只读前置预检，单次 RTT 过滤幂等命中与明显拒绝请求。 */
    public String precheck(long slotId, String requestId, long userId, long nowMs) {
        String prefix = prefix(slotId);
        List<String> keys = List.of(prefix + "meta", prefix + "remaining", prefix + "buyers",
                prefix + "request:" + requestId);
        return redis.execute(precheckScript, keys, Long.toString(userId), Long.toString(nowMs));
    }

    public String reserve(Command command) {
        return redis.execute(reserveScript, keys(command.slotId(), command.requestId()),
                command.requestId(), Long.toString(command.userId()), Long.toString(command.submittedAt()),
                Long.toString(System.currentTimeMillis()));
    }

    public Receipt receipt(long slotId, String requestId) {
        Map<Object, Object> fields = redis.opsForHash().entries(prefix(slotId) + "request:" + requestId);
        if (fields.isEmpty()) {
            return null;
        }
        Object userRaw = fields.get("user");
        Object stateRaw = fields.get("state");
        if (userRaw == null || stateRaw == null) {
            return null;
        }
        try {
            return new Receipt(Long.parseLong(userRaw.toString()), stateRaw.toString());
        } catch (NumberFormatException error) {
            return null;
        }
    }

    public Long apply(Event event) {
        return redis.execute(applyScript, keys(event.slotId(), event.requestId()), event.requestId(),
                Long.toString(event.userId()), event.status().name());
    }

    public List<Command> stalled(long slotId, long threshold) {
        Set<String> members = redis.opsForZSet().rangeByScore(prefix(slotId) + "pending", 0, threshold, 0, 100);
        if (members == null) {
            return List.of();
        }
        return members.stream().map(member -> {
            String[] fields = member.split(":", 2);
            return new Command(fields[0], slotId, Long.parseLong(fields[1]), threshold);
        }).toList();
    }

    public Integer remaining(long slotId) {
        String value = redis.opsForValue().get(prefix(slotId) + "remaining");
        if (value == null) {
            return null;
        }
        try {
            return Integer.valueOf(value);
        } catch (NumberFormatException error) {
            return null;
        }
    }

    public int buyerCount(long slotId) {
        Long size = redis.opsForHash().size(prefix(slotId) + "buyers");
        return size == null ? 0 : size.intValue();
    }

    public int pendingCount(long slotId) {
        Long size = redis.opsForZSet().size(prefix(slotId) + "pending");
        return size == null ? 0 : size.intValue();
    }

    /** 管理员对账修复：以 MySQL 权威余量与活跃预约重建热时段 Redis 快照。 */
    public void rebuildFromDb(LabSlot slot, int mysqlRemainQuota, List<ActiveBuyer> activeBuyers) {
        String prefix = prefix(slot.id());
        long expiresAt = slot.endsAt() + RETENTION.toMillis();
        long ttlMs = Math.max(60_000L, expiresAt - System.currentTimeMillis());

        String metaKey = prefix + "meta";
        String remainKey = prefix + "remaining";
        String buyersKey = prefix + "buyers";
        String pendingKey = prefix + "pending";

        redis.delete(List.of(buyersKey, pendingKey));
        redis.opsForHash().putAll(metaKey, Map.of(
                "opens", Long.toString(slot.opensAt()),
                "ends", Long.toString(slot.endsAt()),
                "expires", Long.toString(expiresAt)
        ));
        redis.expire(metaKey, ttlMs, TimeUnit.MILLISECONDS);
        redis.opsForValue().set(remainKey, Integer.toString(mysqlRemainQuota), Duration.ofMillis(ttlMs));

        if (!activeBuyers.isEmpty()) {
            Map<String, String> buyersMap = new HashMap<>(activeBuyers.size());
            for (ActiveBuyer buyer : activeBuyers) {
                buyersMap.put(Long.toString(buyer.userId()), buyer.requestId());
                String reqKey = prefix + "request:" + buyer.requestId();
                redis.opsForHash().putAll(reqKey, Map.of(
                        "user", Long.toString(buyer.userId()),
                        "state", "CONFIRMED"
                ));
                redis.expire(reqKey, ttlMs, TimeUnit.MILLISECONDS);
            }
            redis.opsForHash().putAll(buyersKey, buyersMap);
            redis.expire(buyersKey, ttlMs, TimeUnit.MILLISECONDS);
        }
    }

    private List<String> keys(long slotId, String requestId) {
        String prefix = prefix(slotId);
        return List.of(prefix + "meta", prefix + "remaining", prefix + "buyers", prefix + "request:" + requestId,
                prefix + "pending");
    }

    private String prefix(long slotId) {
        return "lab:booking:hot:{" + slotId + "}:";
    }

    private static <T> DefaultRedisScript<T> script(String name, Class<T> resultType) {
        DefaultRedisScript<T> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("lua/" + name + ".lua"));
        script.setResultType(resultType);
        return script;
    }

    public record Receipt(long userId, String state) {}
}

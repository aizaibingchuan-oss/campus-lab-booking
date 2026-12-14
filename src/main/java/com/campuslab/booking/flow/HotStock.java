package com.campuslab.booking.flow;

import com.campuslab.booking.store.Models.Command;
import com.campuslab.booking.store.Models.Event;
import com.campuslab.booking.entity.LabSlot;
import com.campuslab.booking.web.ApiProblem;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Redis 只维护热门时段的预占状态。{slotId} 把同一 Lua 的键放在同一槽位。 */
@Component
public class HotStock {
    private static final Duration RETENTION = Duration.ofDays(2);
    private final DefaultRedisScript<Long> warmScript = script("warm", Long.class);
    private final DefaultRedisScript<String> reserveScript = script("reserve", String.class);
    private final DefaultRedisScript<Long> applyScript = script("apply-result", Long.class);
    private final StringRedisTemplate redis;

    public HotStock(StringRedisTemplate redis) {
        this.redis = redis;
    }

    void warm(LabSlot slot) {
        String prefix = prefix(slot.id());
        Long outcome = redis.execute(warmScript, List.of(prefix + "meta", prefix + "remaining"),
                Long.toString(slot.opensAt()), Long.toString(slot.endsAt()), Integer.toString(slot.capacity()),
                Long.toString(slot.endsAt() + RETENTION.toMillis()));
        if (outcome == null || outcome == -1L) {
            throw ApiProblem.unavailable("HOT_STOCK_UNAVAILABLE");
        }
    }

    boolean ready(long slotId) {
        // 这里只检查库存是否存在。格式和快照在 Lua 内与预占一起校验。
        return redis.opsForValue().get(prefix(slotId) + "remaining") != null;
    }

    String reserve(Command command) {
        return redis.execute(reserveScript, keys(command.slotId(), command.requestId()),
                command.requestId(), Long.toString(command.userId()), Long.toString(command.submittedAt()),
                Long.toString(System.currentTimeMillis()));
    }

    Receipt receipt(long slotId, String requestId) {
        Map<Object, Object> fields = redis.opsForHash().entries(prefix(slotId) + "request:" + requestId);
        if (fields.isEmpty()) {
            return null;
        }
        return new Receipt(Long.parseLong((String) fields.get("user")), (String) fields.get("state"));
    }

    Long apply(Event event) {
        return redis.execute(applyScript, keys(event.slotId(), event.requestId()), event.requestId(),
                Long.toString(event.userId()), event.status().name());
    }

    List<Command> stalled(long slotId, long threshold) {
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
        return value == null ? null : Integer.valueOf(value);
    }

    private List<String> keys(long slotId, String requestId) {
        String prefix = prefix(slotId);
        return List.of(prefix + "meta", prefix + "remaining", prefix + "buyers", prefix + "request:" + requestId,
                prefix + "pending");
    }

    private String prefix(long slotId) {
        return "lab:practice:hot:{" + slotId + "}:";
    }

    private static <T> DefaultRedisScript<T> script(String name, Class<T> resultType) {
        DefaultRedisScript<T> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("lua/" + name + ".lua"));
        script.setResultType(resultType);
        return script;
    }

    record Receipt(long userId, String state) {}
}

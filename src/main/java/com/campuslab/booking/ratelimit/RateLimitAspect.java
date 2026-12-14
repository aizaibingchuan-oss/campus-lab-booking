package com.campuslab.booking.ratelimit;

import com.campuslab.booking.observability.BookingMetrics;
import com.campuslab.booking.web.ApiProblem;
import jakarta.servlet.http.HttpServletRequest;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;

/** Redis Lua 令牌桶限流切面：按已认证用户 ID（或客户端 IP）隔离限流，超限返回 HTTP 429。 */
@Aspect
@Component
public class RateLimitAspect {
    private static final Logger LOG = LoggerFactory.getLogger(RateLimitAspect.class);
    private static final long BUCKET_IDLE_TTL_MS = 60_000L;

    private final DefaultRedisScript<Long> rateLimitScript;
    private final StringRedisTemplate redis;
    private final BookingMetrics metrics;
    private final boolean enabled;

    public RateLimitAspect(StringRedisTemplate redis, BookingMetrics metrics,
                           @Value("${lab.ratelimit.enabled:true}") boolean enabled) {
        this.redis = redis;
        this.metrics = metrics;
        this.enabled = enabled;
        this.rateLimitScript = new DefaultRedisScript<>();
        this.rateLimitScript.setLocation(new ClassPathResource("lua/rate-limit.lua"));
        this.rateLimitScript.setResultType(Long.class);
    }

    @Around("@annotation(rateLimit)")
    public Object enforce(ProceedingJoinPoint joinPoint, RateLimit rateLimit) throws Throwable {
        if (!enabled) {
            return joinPoint.proceed();
        }
        String subject = resolveSubject();
        String key = "lab:booking:ratelimit:" + rateLimit.resource() + ":" + subject;
        Long allowed;
        try {
            allowed = redis.execute(rateLimitScript, List.of(key),
                    Integer.toString(rateLimit.capacity()),
                    Double.toString(rateLimit.refillPerSec()),
                    Long.toString(System.currentTimeMillis()),
                    Long.toString(BUCKET_IDLE_TTL_MS));
        } catch (DataAccessException error) {
            if (rateLimit.failClosed()) {
                metrics.recordRateLimitRejected(rateLimit.resource());
                throw ApiProblem.unavailable("RATE_LIMITER_UNAVAILABLE");
            }
            // 非强制关闭场景（例如普通/热门共用提交入口）：Redis 不可用时交由下游路由决定（热门快拒 503，普通走 MySQL）。
            LOG.debug("限流器访问 Redis 失败，按策略降级放行 resource={}", rateLimit.resource(), error);
            return joinPoint.proceed();
        }
        if (allowed == null || allowed == 0L) {
            metrics.recordRateLimitRejected(rateLimit.resource());
            throw new ApiProblem(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_REQUESTS");
        }
        return joinPoint.proceed();
    }

    private String resolveSubject() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof Jwt jwt && jwt.getSubject() != null) {
            return "u:" + jwt.getSubject();
        }
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            HttpServletRequest request = attrs.getRequest();
            String forwarded = request.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                return "ip:" + forwarded.split(",")[0].trim();
            }
            return "ip:" + request.getRemoteAddr();
        }
        return "anonymous";
    }
}

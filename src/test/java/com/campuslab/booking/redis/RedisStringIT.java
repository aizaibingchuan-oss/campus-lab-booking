package com.campuslab.booking.redis;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 连真实 Redis 完成字符串读写。在 IDEA 运行此测试即可复现。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class RedisStringIT {

    // Spring Boot 根据 application.yml 配好连接，再把模板注入到测试里。
    @Autowired
    private StringRedisTemplate redis;

    @Test
    void writesAndReadsStringWithExpiration() {
        // 每次测试使用新 key，方便在客户端按前缀筛选，也避免覆盖其他练习数据。
        String key = "lab:practice:step23:device:" + UUID.randomUUID();
        String deviceCode = "LAB-001";
        Duration lifetime = Duration.ofMinutes(5);

        // opsForValue() 用来操作 Redis 字符串。set 一次性写入值和过期时间。
        ValueOperations<String, String> values = redis.opsForValue();
        values.set(key, deviceCode, lifetime);
        String savedValue = values.get(key);
        Long remainingSeconds = redis.getExpire(key, TimeUnit.SECONDS);

        assertEquals(deviceCode, savedValue);
        assertNotNull(remainingSeconds);
        assertTrue(remainingSeconds > 0 && remainingSeconds <= lifetime.toSeconds());

        // 留五分钟给 Another Redis Desktop Manager 查看，Redis 到期后自动清理。
        System.out.printf("Redis practice key: %s%n", key);
        System.out.printf("GET: %s | TTL: %d s%n", savedValue, remainingSeconds);
    }
}

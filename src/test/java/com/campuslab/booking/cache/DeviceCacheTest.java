package com.campuslab.booking.cache;

import com.campuslab.booking.entity.LabDevice;
import com.campuslab.booking.observability.BookingMetrics;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DeviceCacheTest {
    @Mock private StringRedisTemplate redis;
    @Mock private ValueOperations<String, String> valueOps;

    @Test
    void singleflightPreventsBreakdownUnderConcurrentMisses() throws Exception {
        ConcurrentHashMap<String, String> backing = new ConcurrentHashMap<>();
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(anyString())).thenAnswer(inv -> backing.get(inv.getArgument(0)));
        doAnswer(inv -> {
            backing.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(valueOps).set(anyString(), anyString(), any(Duration.class));

        DeviceCache cache = new DeviceCache(redis, new ObjectMapper(), new BookingMetrics(new SimpleMeterRegistry()));
        AtomicInteger dbCalls = new AtomicInteger();
        int threads = 12;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);

        List<Callable<LabDevice>> tasks = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            tasks.add(() -> {
                ready.countDown();
                start.await();
                return cache.getOrLoad(99L, () -> {
                    dbCalls.incrementAndGet();
                    try {
                        Thread.sleep(30);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    LabDevice d = new LabDevice();
                    d.setId(99L);
                    d.setCode("LAB-099");
                    d.setName("示波器");
                    d.setLocation("A101");
                    return d;
                });
            });
        }
        List<Future<LabDevice>> futures = new ArrayList<>();
        for (Callable<LabDevice> task : tasks) {
            futures.add(pool.submit(task));
        }
        ready.await();
        start.countDown();
        for (Future<LabDevice> future : futures) {
            LabDevice result = future.get();
            assertNotNull(result);
            assertEquals("LAB-099", result.getCode());
        }
        pool.shutdownNow();

        // 12 并发缓存击穿场景下，单飞互斥锁只放行 1 次数据库回源。
        assertEquals(1, dbCalls.get());
        assertEquals(1L, cache.counters().get("databaseReads"));
    }

    @Test
    void fallsBackToDatabaseWhenRedisDown() {
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(anyString())).thenThrow(new QueryTimeoutException("Redis down"));

        DeviceCache cache = new DeviceCache(redis, new ObjectMapper(), new BookingMetrics(new SimpleMeterRegistry()));
        LabDevice expected = new LabDevice();
        expected.setId(5L);
        expected.setCode("LAB-005");

        LabDevice actual = cache.getOrLoad(5L, () -> expected);
        assertEquals("LAB-005", actual.getCode());
        assertEquals(1L, cache.counters().get("databaseReads"));
        assertEquals(1L, cache.counters().get("redisErrors"));
    }
}

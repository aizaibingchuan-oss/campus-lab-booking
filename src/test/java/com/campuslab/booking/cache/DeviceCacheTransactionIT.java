package com.campuslab.booking.cache;

import com.campuslab.booking.entity.LabDevice;
import com.campuslab.booking.mapper.DeviceMapper;
import com.campuslab.booking.service.DeviceService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 使用真实 MySQL 和 Redis 验证缓存失效时机。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class DeviceCacheTransactionIT {

    @Autowired
    private DeviceService devices;

    @Autowired
    private DeviceMapper deviceMapper;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void evictsOnlyAfterDeviceUpdateCommits() {
        LabDevice device = devices.create("TX-" + UUID.randomUUID(), "练习设备", "A 室");
        long id = device.getId();
        String key = "lab:practice:device:detail:" + id;
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);

        try {
            // 先查询一次，把 A 室写进 Redis。后面用独立的 Redis 读取检查 key 是否还在。
            assertEquals("A 室", devices.findById(id).orElseThrow().getLocation());
            String oldCache = redis.opsForValue().get(key);
            assertNotNull(oldCache);

            // 外层事务由测试控制，可以在 Service 返回后决定提交还是回滚。
            transaction.executeWithoutResult(status -> {
                assertTrue(devices.update(id, device.getName(), "B 室"));
                assertEquals("B 室", deviceMapper.selectById(id).getLocation());
                assertEquals(oldCache, redis.opsForValue().get(key));
                status.setRollbackOnly();
            });
            assertEquals("A 室", deviceMapper.selectById(id).getLocation());
            assertEquals(oldCache, redis.opsForValue().get(key));

            transaction.executeWithoutResult(status -> {
                assertTrue(devices.update(id, device.getName(), "C 室"));
                assertEquals(oldCache, redis.opsForValue().get(key));
            });
            assertNull(redis.opsForValue().get(key));
            assertEquals("C 室", devices.findById(id).orElseThrow().getLocation());
        } finally {
            // 只清理测试自己创建的行和缓存 key。
            try {
                deviceMapper.deleteById(id);
            } finally {
                redis.delete(key);
            }
        }
    }
}

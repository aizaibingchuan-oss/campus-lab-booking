package com.campuslab.booking.mapper;

import com.campuslab.booking.entity.LabDevice;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** 对本机练习库做一次真实查询。IT 是 Integration Test，使用 -Dtest=DeviceMapperIT 单独执行。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        // 在这条测试里打印真实 SQL 和参数，便于和上一节手写的查询对照。
        properties = "mybatis-plus.configuration.log-impl=org.apache.ibatis.logging.stdout.StdOutImpl"
)
class DeviceMapperIT {

    @Autowired
    private DeviceMapper deviceMapper;

    @Test
    void selectsDeviceById() {
        LabDevice device = deviceMapper.selectById(1L);

        assertNotNull(device, "练习库应当包含第 7 步插入的设备");
        assertEquals("LAB-001", device.getCode());
        System.out.printf("Device: id=%d, code=%s, name=%s, location=%s%n",
                device.getId(), device.getCode(), device.getName(), device.getLocation());
    }
}

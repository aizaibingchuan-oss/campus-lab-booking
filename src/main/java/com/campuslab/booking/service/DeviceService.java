package com.campuslab.booking.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campuslab.booking.cache.DeviceCache;
import com.campuslab.booking.entity.LabDevice;
import com.campuslab.booking.mapper.DeviceMapper;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/** 设备业务层。查询经缓存，档案写入交给 Mapper。 */
@Service
public class DeviceService {
    private final DeviceMapper deviceMapper;
    private final DeviceCache deviceCache;
    private final ApplicationEventPublisher events;

    public DeviceService(DeviceMapper deviceMapper, DeviceCache deviceCache, ApplicationEventPublisher events) {
        this.deviceMapper = deviceMapper;
        this.deviceCache = deviceCache;
        this.events = events;
    }

    public Optional<LabDevice> findById(long id) {
        // lambda 把查 MySQL 的动作交给缓存，只有需要回源时才执行。
        return Optional.ofNullable(deviceCache.getOrLoad(id, () -> deviceMapper.selectById(id)));
    }

    public List<LabDevice> list() {
        return deviceMapper.selectList(Wrappers.<LabDevice>lambdaQuery()
                .orderByAsc(LabDevice::getId).last("LIMIT 100"));
    }

    @Transactional
    public LabDevice create(String code, String name, String location) {
        LabDevice device = new LabDevice();
        device.setCode(code);
        device.setName(name);
        device.setLocation(location);
        // 插入成功后，MyBatis-Plus 将 MySQL 生成的自增主键写回 device.id。
        deviceMapper.insert(device);
        // 插入后发布事件，事务提交以后清掉这个 ID 可能已有的空值缓存。
        events.publishEvent(new DeviceCache.DeviceChanged(device.getId()));
        return device;
    }

    @Transactional
    public boolean update(long id, String name, String location) {
        // 明确指定修改的列，设备编号和主键不会被写入 SET。
        int updated = deviceMapper.update(null, Wrappers.<LabDevice>lambdaUpdate()
                .eq(LabDevice::getId, id)
                .set(LabDevice::getName, name)
                .set(LabDevice::getLocation, location));
        if (updated > 0) {
            // 事件只带设备 ID。监听器等 MySQL 提交之后再删除旧缓存。
            events.publishEvent(new DeviceCache.DeviceChanged(id));
        }
        return updated > 0;
    }
}

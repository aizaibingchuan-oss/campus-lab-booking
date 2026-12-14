-- 时段由一台设备、一段使用时间和可预约的名额组成。
USE campus_lab_booking_practice;

CREATE TABLE IF NOT EXISTS lab_slot (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '时段主键',
    device_id BIGINT NOT NULL COMMENT '关联 lab_device.id',
    opens_at BIGINT NOT NULL COMMENT '开始接受预约的时间，Unix 毫秒',
    starts_at BIGINT NOT NULL COMMENT '设备开始使用的时间，Unix 毫秒',
    ends_at BIGINT NOT NULL COMMENT '设备使用结束的时间，Unix 毫秒',
    capacity INT NOT NULL COMMENT '这个时段的总名额',
    remaining INT NOT NULL COMMENT '还可以预约的名额',
    PRIMARY KEY (id),
    UNIQUE KEY uk_lab_slot_device_window (device_id, starts_at, ends_at),
    CONSTRAINT fk_lab_slot_device FOREIGN KEY (device_id) REFERENCES lab_device(id)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COMMENT='设备预约时段';

-- 日期字面量按北京时间解释。该设置只影响当前 SQL 连接。
SET time_zone = '+08:00';

-- 给示波器准备一个时段。重复执行时保留已有名额。
INSERT INTO lab_slot (device_id, opens_at, starts_at, ends_at, capacity, remaining)
SELECT device.id,
       UNIX_TIMESTAMP('2026-11-19 09:00:00') * 1000,
       UNIX_TIMESTAMP('2026-12-01 14:00:00') * 1000,
       UNIX_TIMESTAMP('2026-12-01 15:00:00') * 1000,
       1, 1
FROM lab_device AS device
WHERE device.code = 'LAB-001'
ON DUPLICATE KEY UPDATE id = lab_slot.id;

-- 表里存毫秒，输出时除以 1000 转成秒，再显示成可读时间。
SELECT slot.id, device.code,
       FROM_UNIXTIME(slot.opens_at / 1000) AS opens_at,
       FROM_UNIXTIME(slot.starts_at / 1000) AS starts_at,
       FROM_UNIXTIME(slot.ends_at / 1000) AS ends_at,
       slot.capacity, slot.remaining
FROM lab_slot AS slot
JOIN lab_device AS device ON device.id = slot.device_id
ORDER BY slot.id;

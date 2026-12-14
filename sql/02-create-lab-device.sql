-- 设备表放在跟练数据库中。脚本可以重复执行。
USE campus_lab_booking_practice;

CREATE TABLE IF NOT EXISTS lab_device (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '数据库生成的设备主键',
    code VARCHAR(40) NOT NULL COMMENT '实验室给设备分配的编号',
    name VARCHAR(120) NOT NULL COMMENT '设备名称',
    location VARCHAR(120) NOT NULL COMMENT '设备所在位置',
    PRIMARY KEY (id),
    UNIQUE KEY uk_lab_device_code (code)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COMMENT='实验室设备档案';

-- 已存在同编号时保留原记录，方便重复导入示例。
INSERT INTO lab_device (code, name, location)
VALUES ('LAB-001', '数字示波器', '电工实验室 201'),
       ('LAB-002', '光学显微镜', '综合实验室 302')
ON DUPLICATE KEY UPDATE id = lab_device.id;

-- 看一眼当前设备数据，按主键排序便于核对。
SELECT id, code, name, location
FROM lab_device
ORDER BY id;

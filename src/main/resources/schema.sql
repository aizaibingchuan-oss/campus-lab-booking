-- 时间统一采用 Unix 毫秒。
-- 遵循高并发建表规范：业务交易表不建物理外键，避免父表隐式共享锁导致锁升级与死锁；引用完整性在应用事务层保障。
-- lab_booking 使用生成列 active_user_id + 唯一约束，既在 DB 层兜底一人一单，又支持取消/未签到后重新预约并保留历史记录。

CREATE TABLE IF NOT EXISTS lab_user (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    username VARCHAR(48) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    role VARCHAR(16) NOT NULL,
    UNIQUE KEY uk_user_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户表';

CREATE TABLE IF NOT EXISTS lab_device (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    code VARCHAR(40) NOT NULL,
    name VARCHAR(120) NOT NULL,
    location VARCHAR(120) NOT NULL,
    UNIQUE KEY uk_device_code (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='实验室设备表';

CREATE TABLE IF NOT EXISTS lab_slot (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    device_id BIGINT NOT NULL,
    mode VARCHAR(8) NOT NULL DEFAULT 'NORMAL',
    opens_at BIGINT NOT NULL,
    starts_at BIGINT NOT NULL,
    ends_at BIGINT NOT NULL,
    capacity INT NOT NULL,
    remain_quota INT NOT NULL,
    check_in_grace_ms BIGINT NOT NULL DEFAULT 300000,
    INDEX idx_slot_device_time (device_id, starts_at, ends_at),
    INDEX idx_slot_mode_time (mode, opens_at, ends_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='设备可预约时段表';

CREATE TABLE IF NOT EXISTS lab_request (
    request_id CHAR(36) PRIMARY KEY,
    slot_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    booking_id BIGINT NULL,
    reason VARCHAR(40) NULL,
    updated_at BIGINT NOT NULL,
    INDEX idx_request_slot_status (slot_id, status),
    INDEX idx_request_user_updated (user_id, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='预约请求幂等账本';

CREATE TABLE IF NOT EXISTS lab_booking (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    request_id CHAR(36) NOT NULL,
    slot_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    check_in_deadline BIGINT NULL,
    active_user_id BIGINT GENERATED ALWAYS AS
        (CASE WHEN check_in_deadline IS NOT NULL AND status IN ('CONFIRMED', 'CHECKED_IN') THEN user_id ELSE NULL END) STORED,
    UNIQUE KEY uk_booking_request (request_id),
    UNIQUE KEY uk_active_booking (slot_id, active_user_id),
    INDEX idx_booking_deadline (status, check_in_deadline),
    INDEX idx_booking_user_id (user_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='预约记录表';

CREATE TABLE IF NOT EXISTS lab_outbox (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    request_id CHAR(36) NOT NULL,
    slot_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    mode VARCHAR(8) NOT NULL,
    status VARCHAR(16) NOT NULL,
    dispatch_status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at BIGINT NOT NULL,
    locked_until BIGINT NOT NULL DEFAULT 0,
    published_at BIGINT NULL,
    last_error VARCHAR(255) NULL,
    INDEX idx_outbox_claim (dispatch_status, next_attempt_at, locked_until, id),
    INDEX idx_outbox_slot_status (slot_id, dispatch_status),
    UNIQUE KEY uk_outbox_request_status (request_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='事务外发件箱表';

CREATE TABLE IF NOT EXISTS lab_notice (
    event_id BIGINT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    request_id CHAR(36) NOT NULL,
    status VARCHAR(16) NOT NULL,
    INDEX idx_notice_user (user_id, event_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户站内通知表';

CREATE TABLE IF NOT EXISTS lab_dead_letter (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    topic VARCHAR(128) NOT NULL,
    msg_id VARCHAR(128) NULL,
    msg_key VARCHAR(128) NULL,
    payload TEXT NOT NULL,
    error_type VARCHAR(128) NOT NULL,
    error_message VARCHAR(512) NULL,
    reconsume_times INT NOT NULL DEFAULT 0,
    created_at BIGINT NOT NULL,
    INDEX idx_dlq_topic_created (topic, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='MQ消费死信落库表';

INSERT INTO lab_device (code, name, location)
VALUES ('LAB-001', '数字示波器', '电工实验室 201'),
       ('LAB-002', '光学显微镜', '综合实验室 302')
ON DUPLICATE KEY UPDATE id = lab_device.id;

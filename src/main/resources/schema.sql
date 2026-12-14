-- 时间统一采用 Unix 毫秒。活跃用户唯一列让取消后可以建立新的预约，也保留旧记录。
CREATE TABLE IF NOT EXISTS lab_user (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    username VARCHAR(48) NOT NULL UNIQUE,
    password_hash VARCHAR(100) NOT NULL,
    role VARCHAR(16) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS lab_device (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    code VARCHAR(40) NOT NULL UNIQUE,
    name VARCHAR(120) NOT NULL,
    location VARCHAR(120) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS lab_slot (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    device_id BIGINT NOT NULL,
    mode VARCHAR(8) NOT NULL DEFAULT 'NORMAL',
    opens_at BIGINT NOT NULL,
    starts_at BIGINT NOT NULL,
    ends_at BIGINT NOT NULL,
    capacity INT NOT NULL,
    remaining INT NOT NULL,
    check_in_grace_ms BIGINT NOT NULL DEFAULT 300000,
    INDEX idx_slot_device_time (device_id, starts_at, ends_at),
    FOREIGN KEY (device_id) REFERENCES lab_device(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS lab_request (
    request_id CHAR(36) PRIMARY KEY,
    slot_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    booking_id BIGINT NULL,
    reason VARCHAR(40) NULL,
    updated_at BIGINT NOT NULL,
    INDEX idx_request_slot_status (slot_id, status),
    FOREIGN KEY (slot_id) REFERENCES lab_slot(id),
    FOREIGN KEY (user_id) REFERENCES lab_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS lab_booking (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    request_id CHAR(36) NOT NULL UNIQUE,
    slot_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    check_in_deadline BIGINT NULL,
    active_user_id BIGINT GENERATED ALWAYS AS
        (CASE WHEN check_in_deadline IS NOT NULL AND status IN ('CONFIRMED', 'CHECKED_IN') THEN user_id ELSE NULL END) STORED,
    UNIQUE KEY uk_active_booking (slot_id, active_user_id),
    INDEX idx_booking_deadline (status, check_in_deadline),
    FOREIGN KEY (request_id) REFERENCES lab_request(request_id),
    FOREIGN KEY (slot_id) REFERENCES lab_slot(id),
    FOREIGN KEY (user_id) REFERENCES lab_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS lab_outbox (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    request_id CHAR(36) NOT NULL,
    slot_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    mode VARCHAR(8) NOT NULL,
    status VARCHAR(16) NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at BIGINT NOT NULL,
    published_at BIGINT NULL,
    INDEX idx_outbox_due (published_at, next_attempt_at, id),
    UNIQUE KEY uk_outbox_request_status (request_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS lab_notice (
    event_id BIGINT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    request_id CHAR(36) NOT NULL,
    status VARCHAR(16) NOT NULL,
    INDEX idx_notice_user (user_id, event_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO lab_device (code, name, location)
VALUES ('LAB-001', '数字示波器', '电工实验室 201'),
       ('LAB-002', '光学显微镜', '综合实验室 302')
ON DUPLICATE KEY UPDATE id = lab_device.id;

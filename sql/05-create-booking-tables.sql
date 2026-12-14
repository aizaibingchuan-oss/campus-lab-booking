USE campus_lab_booking_practice;

-- 记录一次预约尝试的处理结果。即使没约成功，也可以通过请求 ID 找回结果。
CREATE TABLE IF NOT EXISTS lab_request (
    request_id CHAR(36) NOT NULL COMMENT '预约请求唯一标识',
    slot_id BIGINT NOT NULL COMMENT '要预约的时段',
    user_id BIGINT NOT NULL COMMENT '发起请求的账号',
    status VARCHAR(16) NOT NULL COMMENT '请求当前状态',
    reason VARCHAR(40) NULL COMMENT '请求失败原因',
    updated_at BIGINT NOT NULL COMMENT '状态更新时间，Unix 毫秒',
    PRIMARY KEY (request_id),
    CONSTRAINT fk_lab_request_slot FOREIGN KEY (slot_id) REFERENCES lab_slot(id),
    CONSTRAINT fk_lab_request_user FOREIGN KEY (user_id) REFERENCES lab_user(id)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COMMENT='预约请求账本';

-- 确认成功后才写入预约。一个请求 ID 最多关联一条预约记录。
CREATE TABLE IF NOT EXISTS lab_booking (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '数据库生成的预约主键',
    request_id CHAR(36) NOT NULL COMMENT '关联发起这笔预约的请求',
    slot_id BIGINT NOT NULL COMMENT '预约的时段',
    user_id BIGINT NOT NULL COMMENT '预约的账号',
    status VARCHAR(16) NOT NULL COMMENT '预约当前状态',
    PRIMARY KEY (id),
    UNIQUE KEY uk_lab_booking_request (request_id),
    CONSTRAINT fk_lab_booking_request FOREIGN KEY (request_id) REFERENCES lab_request(request_id),
    CONSTRAINT fk_lab_booking_slot FOREIGN KEY (slot_id) REFERENCES lab_slot(id),
    CONSTRAINT fk_lab_booking_user FOREIGN KEY (user_id) REFERENCES lab_user(id)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COMMENT='预约记录';

-- 从请求出发查预约。尚未产生预约时，booking_id 显示 NULL。
SELECT request.request_id, request.user_id, request.slot_id,
       request.status AS request_status, booking.id AS booking_id,
       booking.status AS booking_status
FROM lab_request AS request
LEFT JOIN lab_booking AS booking ON booking.request_id = request.request_id
ORDER BY request.updated_at, request.request_id;

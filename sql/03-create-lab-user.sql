-- 第 11 步：账号资料放在练习库里。脚本允许重复执行。
USE campus_lab_booking_practice;

CREATE TABLE IF NOT EXISTS lab_user (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '账号主键',
    username VARCHAR(48) NOT NULL COMMENT '登录用户名',
    password_hash VARCHAR(100) NOT NULL COMMENT 'BCrypt 密码哈希',
    role VARCHAR(16) NOT NULL DEFAULT 'STUDENT' COMMENT 'STUDENT 学生，ADMIN 管理员',
    PRIMARY KEY (id),
    UNIQUE KEY uk_lab_user_username (username)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COMMENT='系统账号';

-- 运行 PasswordStorageIT 后，这里可以看到演示账号的哈希。
SELECT id, username, password_hash, role
FROM lab_user
ORDER BY id;

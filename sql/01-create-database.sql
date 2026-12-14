-- 用独立的数据库存放跟练数据。IF NOT EXISTS 允许重复执行。
CREATE DATABASE IF NOT EXISTS campus_lab_booking_practice
    DEFAULT CHARACTER SET utf8mb4;

-- 选中本次连接接下来要使用的数据库。
USE campus_lab_booking_practice;

-- 检查选中的是练习库。
SELECT DATABASE() AS current_database;

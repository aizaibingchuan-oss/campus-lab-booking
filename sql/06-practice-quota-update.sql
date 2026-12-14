USE campus_lab_booking_practice;

-- 在同一个 SQL 控制台执行整个练习。最后用 ROLLBACK 撤销练习扣减。
START TRANSACTION;

-- 使用第 16 步准备的时段。初始 remaining 为 1 时，可以看到一次成功和一次失败。
SET @practice_slot_id = 1;
SELECT id, capacity, remaining AS remaining_before
FROM lab_slot
WHERE id = @practice_slot_id;

-- 名额大于 0 时才扣 1。判断和扣减都在这一条 UPDATE 里完成。
UPDATE lab_slot
SET remaining = remaining - 1
WHERE id = @practice_slot_id AND remaining > 0;

-- ROW_COUNT() 紧跟 UPDATE，表示刚才改了几行。1 表示扣到了名额。
SELECT ROW_COUNT() AS first_attempt_affected_rows;

-- 模拟第二次申请。同一个时段已经没有余量，条件不成立，改动 0 行。
UPDATE lab_slot
SET remaining = remaining - 1
WHERE id = @practice_slot_id AND remaining > 0;

SELECT ROW_COUNT() AS second_attempt_affected_rows;

SELECT id, remaining AS remaining_in_transaction
FROM lab_slot
WHERE id = @practice_slot_id;

-- 回到练习开始前的状态，方便重复运行。
ROLLBACK;

SELECT id, remaining AS remaining_after_rollback
FROM lab_slot
WHERE id = @practice_slot_id;

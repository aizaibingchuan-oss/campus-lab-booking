package com.campuslab.booking.store;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 补齐前 28 步已经建好的表。每项变更可独立重跑。 */
@Component
@DependsOnDatabaseInitialization
public class PracticeSchemaUpgrade {
    private final JdbcTemplate sql;

    public PracticeSchemaUpgrade(JdbcTemplate sql) {
        this.sql = sql;
    }

    @PostConstruct
    void upgrade() {
        addColumn("lab_slot", "mode", "VARCHAR(8) NOT NULL DEFAULT 'NORMAL'");
        addColumn("lab_slot", "check_in_grace_ms", "BIGINT NOT NULL DEFAULT 300000");
        addColumn("lab_request", "booking_id", "BIGINT NULL");
        addColumn("lab_booking", "check_in_deadline", "BIGINT NULL");
        // 旧预约没有截止时间，保留历史状态。新预约满足按时段和用户唯一的约束。
        addColumn("lab_booking", "active_user_id", """
                BIGINT GENERATED ALWAYS AS (CASE WHEN check_in_deadline IS NOT NULL
                  AND status IN ('CONFIRMED', 'CHECKED_IN') THEN user_id ELSE NULL END) STORED
                """);
        addIndex("lab_booking", "uk_active_booking", "UNIQUE INDEX uk_active_booking (slot_id, active_user_id)");
        addIndex("lab_booking", "idx_booking_deadline", "INDEX idx_booking_deadline (status, check_in_deadline)");
        sql.update("""
                UPDATE lab_request r JOIN lab_booking b ON b.request_id = r.request_id
                SET r.booking_id = b.id WHERE r.booking_id IS NULL
                """);
    }

    private void addColumn(String table, String column, String definition) {
        Integer found = sql.queryForObject("""
                SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?
                """, Integer.class, table, column);
        if (found == 0) {
            sql.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
        }
    }

    private void addIndex(String table, String index, String definition) {
        Integer found = sql.queryForObject("""
                SELECT COUNT(*) FROM information_schema.STATISTICS
                WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND INDEX_NAME = ?
                """, Integer.class, table, index);
        if (found == 0) {
            sql.execute("ALTER TABLE " + table + " ADD " + definition);
        }
    }
}

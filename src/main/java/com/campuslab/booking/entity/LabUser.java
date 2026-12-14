package com.campuslab.booking.entity;

/** 账号表的查询结果，字段顺序与 UserMapper 的 SELECT 列顺序一致。 */
public record LabUser(long id, String username, String passwordHash, String role) {
    @Override
    public String toString() {
        return "LabUser[id=" + id + ", username=" + username + ", role=" + role + "]";
    }
}

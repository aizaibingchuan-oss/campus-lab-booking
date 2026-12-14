package com.campuslab.booking.dto;

/** 注册和登录成功时返回的公开资料，包含账号 ID、用户名和角色。 */
public record RegisteredUser(long id, String username, String role) {
}

package com.campuslab.booking.dto;

/** 登录成功后返回账号公开资料和签发好的 JWT。 */
public record LoginResponse(long id, String username, String role, String token) {
    @Override
    public String toString() {
        return "LoginResponse[id=" + id + ", username=" + username + ", role=" + role + "]";
    }
}

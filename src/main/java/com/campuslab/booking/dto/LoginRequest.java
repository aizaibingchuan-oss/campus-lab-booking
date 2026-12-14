package com.campuslab.booking.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 登录请求携带待校验的用户名和密码。 */
public record LoginRequest(
        @NotBlank @Pattern(regexp = "[A-Za-z0-9_.-]{3,48}") String username,
        @NotBlank @Size(max = 72) String password
) {
    @Override
    public String toString() {
        return "LoginRequest[username=" + username + ", password=<redacted>]";
    }
}

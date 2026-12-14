package com.campuslab.booking.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 注册请求只接收用户名和密码，学生角色由服务端赋值。 */
//用于接收用户名和密码
public record RegisterRequest(
        @NotBlank @Pattern(regexp = "[A-Za-z0-9_.-]{3,48}") String username,
        @NotBlank @Size(min = 8, max = 72) String password
) {
    // record 默认生成的 toString 会包含各个字段，这里避免密码进入调试日志。
    @Override
    public String toString() {
        return "RegisterRequest[username=" + username + ", password=<redacted>]";
    }
}

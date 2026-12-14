package com.campuslab.booking.security;

import com.campuslab.booking.entity.LabUser;
import com.campuslab.booking.mapper.UserMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

/** 启动时按配置初始化管理员账号（幂等校验）。 */
@Component
public class AdminBootstrap implements ApplicationRunner {
    private final UserMapper users;
    private final String username;
    private final String password;

    public AdminBootstrap(UserMapper users,
                          @Value("${lab.admin-username:lab-admin}") String username,
                          @Value("${lab.admin-password:}") String password) {
        this.users = users;
        this.username = username;
        this.password = password;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (password.isBlank()) {
            return;
        }
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
        LabUser admin = users.findByUsername(username);
        if (admin == null) {
            users.insertAdmin(username, encoder.encode(password));
            return;
        }
        if (!"ADMIN".equals(admin.role()) || !encoder.matches(password, admin.passwordHash())) {
            throw new IllegalStateException("现有管理员账号 " + username + " 与当前配置密码不匹配");
        }
    }
}

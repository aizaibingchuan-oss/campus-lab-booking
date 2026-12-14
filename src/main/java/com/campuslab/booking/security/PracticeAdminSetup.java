package com.campuslab.booking.security;

import com.campuslab.booking.entity.LabUser;
import com.campuslab.booking.mapper.UserMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/** 本地启动脚本提供密码时，首次创建固定的演示管理员。 */
@Component
public class PracticeAdminSetup implements ApplicationRunner {
    private static final String USERNAME = "lab-practice-admin";
    private final UserMapper users;
    private final String password;

    public PracticeAdminSetup(UserMapper users, @Value("${lab.admin-password}") String password) {
        this.users = users;
        this.password = password;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (password.isBlank()) {
            return;
        }
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
        LabUser admin = users.findByUsername(USERNAME);
        if (admin == null) {
            users.insertAdmin(USERNAME, encoder.encode(password));
            return;
        }
        if (!"ADMIN".equals(admin.role()) || !encoder.matches(password, admin.passwordHash())) {
            throw new IllegalStateException("现有 lab-practice-admin 与本地启动配置不匹配");
        }
    }
}

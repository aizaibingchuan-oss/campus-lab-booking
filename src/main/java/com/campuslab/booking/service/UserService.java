package com.campuslab.booking.service;

import com.campuslab.booking.dto.RegisteredUser;
import com.campuslab.booking.entity.LabUser;
import com.campuslab.booking.mapper.UserMapper;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** 处理注册和登录，负责生成密码哈希和校验输入的密码。 */
@Service
public class UserService {
    private final UserMapper userMapper;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();
    private final String missingUserHash = passwordEncoder.encode("missing-user-check");

    public UserService(UserMapper userMapper) {
        this.userMapper = userMapper;
    }

    @Transactional
    public RegisteredUser register(String username, String password) {
        validatePasswordLength(password);
        // 统一用小写保存用户名，使注册时的大小写规则保持一致。
        String normalizedUsername = username.toLowerCase(Locale.ROOT);
        String hash = passwordEncoder.encode(password);
        userMapper.insertStudent(normalizedUsername, hash);
        LabUser user = userMapper.findByUsername(normalizedUsername);
        return new RegisteredUser(user.id(), user.username(), user.role());
    }

    public RegisteredUser login(String username, String password) {
        validatePasswordLength(password);
        LabUser user = userMapper.findByUsername(username.toLowerCase(Locale.ROOT));
        // 查不到账号时也做一次 BCrypt 校验，减少两种失败的响应时间差异。
        String hash = user == null ? missingUserHash : user.passwordHash();
        boolean matches = passwordEncoder.matches(password, hash);
        if (user == null || !matches) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "用户名或密码错误");
        }
        return new RegisteredUser(user.id(), user.username(), user.role());
    }

    private void validatePasswordLength(String password) {
        // BCrypt 的上限是 72 字节，UTF-8 中一个中文字符会占多个字节。
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "密码超过 72 字节");
        }
    }
}

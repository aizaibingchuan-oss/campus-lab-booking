package com.campuslab.booking.controller;

import com.campuslab.booking.dto.LoginRequest;
import com.campuslab.booking.dto.LoginResponse;
import com.campuslab.booking.dto.RegisterRequest;
import com.campuslab.booking.dto.RegisteredUser;
import com.campuslab.booking.security.JwtTokenService;
import com.campuslab.booking.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** 接收注册和登录请求，密码校验由 UserService 负责。 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final UserService userService;
    private final JwtTokenService jwtTokenService;

    public AuthController(UserService userService, JwtTokenService jwtTokenService) {
        this.userService = userService;
        this.jwtTokenService = jwtTokenService;
    }

    @Operation(summary = "注册学生账号")
    @PostMapping("/register")
    public ResponseEntity<RegisteredUser> register(@Valid @RequestBody RegisterRequest request) {
        try {
            RegisteredUser user = userService.register(request.username(), request.password());
            return ResponseEntity.status(HttpStatus.CREATED).body(user);
        } catch (DuplicateKeyException error) {
            // 同名并发注册也由数据库唯一约束裁决，冲突时转为 HTTP 409。
            throw new ResponseStatusException(HttpStatus.CONFLICT, "用户名已存在", error);
        }
    }

    @Operation(summary = "登录并获取 JWT")
    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest request) {
        // 先校验登录密码，通过后才使用账号资料签发 JWT。
        RegisteredUser user = userService.login(request.username(), request.password());
        return new LoginResponse(user.id(), user.username(), user.role(), jwtTokenService.issue(user));
    }
}

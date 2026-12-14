package com.campuslab.booking.web;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/** 单独定义业务错误码，实验脚本可用响应状态与错误码断言结果。 */
public class ApiProblem extends RuntimeException {
    private final HttpStatus status;

    public ApiProblem(HttpStatus status, String code) {
        super(code);
        this.status = status;
    }

    public static ApiProblem missing(String code) {
        return new ApiProblem(HttpStatus.NOT_FOUND, code);
    }

    public static ApiProblem conflict(String code) {
        return new ApiProblem(HttpStatus.CONFLICT, code);
    }

    public static ApiProblem unavailable(String code) {
        return new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, code);
    }

    @RestControllerAdvice
    public static class Handler {
        @ExceptionHandler(ApiProblem.class)
        ResponseEntity<Map<String, String>> handle(ApiProblem error) {
            return ResponseEntity.status(error.status).body(Map.of("error", error.getMessage()));
        }
    }
}

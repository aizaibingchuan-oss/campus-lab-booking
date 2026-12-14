package com.campuslab.booking.web;

import org.springframework.http.HttpStatus;

/** 统一业务异常，携带精确 HTTP 状态码与机器可读错误码。 */
public class ApiProblem extends RuntimeException {
    private final HttpStatus status;

    public ApiProblem(HttpStatus status, String code) {
        super(code);
        this.status = status;
    }

    public HttpStatus status() {
        return status;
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
}

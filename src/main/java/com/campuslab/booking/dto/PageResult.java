package com.campuslab.booking.dto;

import java.util.List;

/** 轻量分页响应 DTO。 */
public record PageResult<T>(int page, int size, long total, List<T> items) {
}

package com.campuslab.booking.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 新增设备请求。客户端提供设备档案，主键由 MySQL 生成。 */
public record CreateDeviceRequest(
        @NotBlank @Size(max = 40) String code,
        @NotBlank @Size(max = 120) String name,
        @NotBlank @Size(max = 120) String location
) {
}

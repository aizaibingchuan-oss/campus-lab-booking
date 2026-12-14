package com.campuslab.booking.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 修改设备档案只接收名称和位置。要修改哪台设备由 URL 里的 id 决定。 */
public record UpdateDeviceRequest(
        @NotBlank @Size(max = 120) String name,
        @NotBlank @Size(max = 120) String location
) {
}

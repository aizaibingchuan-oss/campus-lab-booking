package com.campuslab.booking.controller;

import com.campuslab.booking.dto.CreateDeviceRequest;
import com.campuslab.booking.dto.UpdateDeviceRequest;
import com.campuslab.booking.entity.LabDevice;
import com.campuslab.booking.entity.LabSlot;
import com.campuslab.booking.flow.SlotCatalog;
import com.campuslab.booking.service.DeviceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.util.List;

/** 设备档案的 HTTP 入口，负责读取 URL 参数和 JSON 请求体。 */
@RestController
@RequestMapping("/api")
public class DeviceController {
    private final DeviceService deviceService;
    private final SlotCatalog slots;

    public DeviceController(DeviceService deviceService, SlotCatalog slots) {
        this.deviceService = deviceService;
        this.slots = slots;
    }

    @Operation(summary = "查询设备列表")
    @GetMapping("/devices")
    public List<LabDevice> list() {
        return deviceService.list();
    }

    @Operation(summary = "按 ID 查询设备")
    @GetMapping("/devices/{id}")
    public ResponseEntity<LabDevice> getById(@PathVariable("id") long id) {
        // 查到设备时返回 200 和设备 JSON，查不到时返回 404。
        return ResponseEntity.of(deviceService.findById(id));
    }

    @Operation(summary = "查询设备的预约时段")
    @GetMapping("/devices/{id}/slots")
    public ResponseEntity<List<LabSlot>> listSlots(@PathVariable("id") long id) {
        if (deviceService.findById(id).isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(slots.forDevice(id));
    }

    @Operation(summary = "新增设备")
    @SecurityRequirement(name = "bearerAuth")
    @PostMapping({"/devices", "/admin/devices"})
    public ResponseEntity<LabDevice> create(@Valid @RequestBody CreateDeviceRequest request) {
        try {
            LabDevice device = deviceService.create(request.code(), request.name(), request.location());
            // 201 表示创建成功，Location 响应头指向新设备的查询地址。
            return ResponseEntity.created(URI.create("/api/devices/" + device.getId())).body(device);
        } catch (DuplicateKeyException error) {
            // 复用第 7 步建好的唯一约束，由数据库最终判断编号是否冲突。
            throw new ResponseStatusException(HttpStatus.CONFLICT, "设备编号已存在", error);
        }
    }

    @Operation(summary = "修改设备名称和位置")
    @SecurityRequirement(name = "bearerAuth")
    @PutMapping({"/devices/{id}", "/admin/devices/{id}"})
    public ResponseEntity<Void> update(@PathVariable("id") long id, @Valid @RequestBody UpdateDeviceRequest request) {
        if (!deviceService.update(id, request.name(), request.location())) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.noContent().build();
    }
}

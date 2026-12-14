package com.campuslab.booking.controller;

import com.campuslab.booking.entity.LabSlot;
import com.campuslab.booking.flow.ReservationService;
import com.campuslab.booking.flow.SlotCatalog;
import com.campuslab.booking.store.Models.Mode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 管理员创建预约时段，热门时段可在放号前预热。 */
@RestController
@RequestMapping("/api/admin/slots")
@SecurityRequirement(name = "bearerAuth")
public class AdminSlotController {
    private final SlotCatalog slots;
    private final ReservationService reservations;

    public AdminSlotController(SlotCatalog slots, ReservationService reservations) {
        this.slots = slots;
        this.reservations = reservations;
    }

    @Operation(summary = "创建普通或热门时段")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public LabSlot create(@Valid @RequestBody CreateSlot input) {
        return slots.create(input.deviceId(), input.mode(), input.opensAt(), input.startsAt(),
                input.endsAt(), input.capacity(), input.checkInGraceMs());
    }

    @Operation(summary = "预热热门时段库存")
    @PostMapping("/{id}/warm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void warm(@PathVariable("id") long id) {
        reservations.warm(id);
    }

    public record CreateSlot(@Positive long deviceId, @NotNull Mode mode, @Positive long opensAt,
                             @Positive long startsAt, @Positive long endsAt, @Min(1) @Max(10000) int capacity,
                             @Min(500) @Max(3600000) long checkInGraceMs) {
    }
}

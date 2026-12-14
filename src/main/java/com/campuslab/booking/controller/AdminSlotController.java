package com.campuslab.booking.controller;

import com.campuslab.booking.entity.LabSlot;
import com.campuslab.booking.flow.HotReconcileService;
import com.campuslab.booking.flow.ReservationService;
import com.campuslab.booking.flow.SlotCatalog;
import com.campuslab.booking.store.Models.Mode;
import com.campuslab.booking.store.Models.ReconcileReport;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 管理员时段管理：创建时段、热门预热、Redis-MySQL 对账与重建修复。 */
@RestController
@RequestMapping("/api/admin/slots")
@SecurityRequirement(name = "bearerAuth")
public class AdminSlotController {
    private final SlotCatalog slots;
    private final ReservationService reservations;
    private final HotReconcileService reconcileService;

    public AdminSlotController(SlotCatalog slots, ReservationService reservations,
                               HotReconcileService reconcileService) {
        this.slots = slots;
        this.reservations = reservations;
        this.reconcileService = reconcileService;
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

    @Operation(summary = "核对热门时段 Redis 与 MySQL 一致性")
    @GetMapping("/{id}/reconcile")
    public ReconcileReport inspect(@PathVariable("id") long id) {
        return reconcileService.inspect(id);
    }

    @Operation(summary = "以 MySQL 权威账本修复重建 Redis 热库存")
    @PostMapping("/{id}/reconcile/repair")
    public ReconcileReport repair(@PathVariable("id") long id,
                                  @RequestParam(name = "force", defaultValue = "false") boolean force) {
        return reconcileService.repair(id, force);
    }

    public record CreateSlot(@Positive long deviceId, @NotNull Mode mode, @Positive long opensAt,
                             @Positive long startsAt, @Positive long endsAt, @Min(1) @Max(10000) int capacity,
                             @Min(500) @Max(3600000) long checkInGraceMs) {
    }
}

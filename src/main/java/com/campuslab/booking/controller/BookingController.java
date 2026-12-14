package com.campuslab.booking.controller;

import com.campuslab.booking.dto.BookingReceipt;
import com.campuslab.booking.dto.PageResult;
import com.campuslab.booking.entity.LabBooking;
import com.campuslab.booking.ratelimit.RateLimit;
import com.campuslab.booking.service.BookingService;
import com.campuslab.booking.store.Models.Notice;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** 预约、进度查询、取消、签到与通知 HTTP 入口。 */
@RestController
@RequestMapping("/api")
public class BookingController {
    private final BookingService bookingService;

    public BookingController(BookingService bookingService) {
        this.bookingService = bookingService;
    }

    @Operation(summary = "提交普通或热门预约")
    @SecurityRequirement(name = "bearerAuth")
    @RateLimit(resource = "booking-submit", capacity = 12, refillPerSec = 5.0, failClosed = false)
    @PostMapping("/slots/{slotId}/bookings")
    public ResponseEntity<BookingReceipt> reserve(
            @PathVariable("slotId") long slotId,
            @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "客户端生成的 UUID。同一次预约重试时复用原值")
            @RequestHeader(name = "Idempotency-Key", required = false) UUID idempotencyKey) {
        long userId = Long.parseLong(jwt.getSubject());
        BookingReceipt receipt = bookingService.reserve(slotId, userId, idempotencyKey);
        HttpStatus status = switch (receipt.status()) {
            case "FAILED" -> HttpStatus.CONFLICT;
            case "PENDING" -> HttpStatus.ACCEPTED;
            default -> HttpStatus.OK;
        };
        return ResponseEntity.status(status).body(receipt);
    }

    @Operation(summary = "查询我的预约请求结果")
    @SecurityRequirement(name = "bearerAuth")
    @GetMapping("/slots/{slotId}/requests/{requestId}")
    public BookingReceipt result(@PathVariable("slotId") long slotId,
                                 @PathVariable("requestId") UUID requestId,
                                 @AuthenticationPrincipal Jwt jwt) {
        return bookingService.result(slotId, Long.parseLong(jwt.getSubject()), requestId);
    }

    @Operation(summary = "分页查询我的预约记录")
    @SecurityRequirement(name = "bearerAuth")
    @GetMapping("/bookings/me")
    public PageResult<LabBooking> myBookings(
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size,
            @AuthenticationPrincipal Jwt jwt) {
        return bookingService.myBookings(Long.parseLong(jwt.getSubject()), page, size);
    }

    @Operation(summary = "取消我的预约并归还名额")
    @SecurityRequirement(name = "bearerAuth")
    @PostMapping("/bookings/{bookingId}/cancel")
    public BookingReceipt cancel(@PathVariable("bookingId") long bookingId, @AuthenticationPrincipal Jwt jwt) {
        return bookingService.cancel(bookingId, Long.parseLong(jwt.getSubject()));
    }

    @Operation(summary = "预约签到")
    @SecurityRequirement(name = "bearerAuth")
    @PostMapping("/bookings/{bookingId}/check-in")
    public BookingReceipt checkIn(@PathVariable("bookingId") long bookingId, @AuthenticationPrincipal Jwt jwt) {
        return bookingService.checkIn(bookingId, Long.parseLong(jwt.getSubject()));
    }

    @Operation(summary = "查看我的站内通知")
    @SecurityRequirement(name = "bearerAuth")
    @GetMapping("/notifications")
    public List<Notice> notices(@AuthenticationPrincipal Jwt jwt) {
        return bookingService.notices(Long.parseLong(jwt.getSubject()));
    }
}

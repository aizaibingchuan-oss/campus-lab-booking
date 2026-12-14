package com.campuslab.booking.dto;

/** 提交和查询共用的回执。失败时 bookingId 为 null，reason 说明失败原因。 */
public record BookingReceipt(String requestId, long slotId, Long bookingId, String status, String reason) {
}

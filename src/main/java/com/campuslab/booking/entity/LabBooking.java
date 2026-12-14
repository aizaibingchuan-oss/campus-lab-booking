package com.campuslab.booking.entity;

import com.campuslab.booking.store.Models.Status;

/** 预约记录。旧版历史记录可以没有签到期限。 */
public record LabBooking(long id, String requestId, long slotId, long userId, Status status,
                         Long checkInDeadline) {
}

package com.campuslab.booking.entity;

import com.campuslab.booking.store.Models.Mode;

/** 时段建成后配置固定，时间统一为 Unix 毫秒。 */
public record LabSlot(long id, long deviceId, Mode mode, long opensAt, long startsAt,
                      long endsAt, int capacity, long checkInGraceMs) {
}

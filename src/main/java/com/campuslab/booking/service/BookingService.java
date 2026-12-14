package com.campuslab.booking.service;

import com.campuslab.booking.dto.BookingReceipt;
import com.campuslab.booking.dto.PageResult;
import com.campuslab.booking.entity.LabBooking;
import com.campuslab.booking.flow.BookingTransactions;
import com.campuslab.booking.flow.ReservationService;
import com.campuslab.booking.mapper.BookingMapper;
import com.campuslab.booking.store.Models.Notice;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/** 预约应用层服务：整合预约提交、状态查询、取消、签到、个人历史列表与站内通知。 */
@Service
public class BookingService {
    private final ReservationService reservations;
    private final BookingTransactions transactions;
    private final BookingMapper bookings;

    public BookingService(ReservationService reservations, BookingTransactions transactions, BookingMapper bookings) {
        this.reservations = reservations;
        this.transactions = transactions;
        this.bookings = bookings;
    }

    public BookingReceipt reserve(long slotId, long userId, UUID idempotencyKey) {
        return receipt(reservations.submit(slotId, userId, idempotencyKey));
    }

    public BookingReceipt result(long slotId, long userId, UUID requestId) {
        return receipt(reservations.result(slotId, userId, requestId.toString()));
    }

    public BookingReceipt cancel(long bookingId, long userId) {
        return receipt(transactions.cancel(bookingId, userId));
    }

    public BookingReceipt checkIn(long bookingId, long userId) {
        return receipt(transactions.checkIn(bookingId, userId));
    }

    public PageResult<LabBooking> myBookings(long userId, int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(100, Math.max(1, size));
        int offset = (safePage - 1) * safeSize;
        long total = bookings.countUserBookings(userId);
        List<LabBooking> items = total == 0 ? List.of() : bookings.userBookings(userId, safeSize, offset);
        return new PageResult<>(safePage, safeSize, total, items);
    }

    public List<Notice> notices(long userId) {
        return bookings.notices(userId);
    }

    private BookingReceipt receipt(ReservationService.Receipt result) {
        return new BookingReceipt(result.requestId(), result.slotId(), result.bookingId(),
                result.status().name(), result.reason());
    }

    private BookingReceipt receipt(LabBooking result) {
        return new BookingReceipt(result.requestId(), result.slotId(), result.id(), result.status().name(), null);
    }
}

package com.campuslab.booking.mapper;

import com.campuslab.booking.entity.LabBooking;
import com.campuslab.booking.entity.LabSlot;
import com.campuslab.booking.store.Models.ActiveBuyer;
import com.campuslab.booking.store.Models.DeadLetter;
import com.campuslab.booking.store.Models.Event;
import com.campuslab.booking.store.Models.Mode;
import com.campuslab.booking.store.Models.Notice;
import com.campuslab.booking.store.Models.OutboxDeadEvent;
import com.campuslab.booking.store.Models.Quota;
import com.campuslab.booking.store.Models.Request;
import com.campuslab.booking.store.Models.Status;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/** 手写条件 SQL 用于并发控制、Outbox SKIP LOCKED 认领与对账。 */
@Mapper
public interface BookingMapper {
    String SLOT_FIELDS = "id, device_id, mode, opens_at, starts_at, ends_at, capacity, check_in_grace_ms";
    String REQUEST_FIELDS = "request_id, slot_id, user_id, status, booking_id, reason, updated_at";
    String BOOKING_FIELDS = "id, request_id, slot_id, user_id, status, check_in_deadline";

    @Select("SELECT " + SLOT_FIELDS + " FROM lab_slot ORDER BY id")
    List<LabSlot> allSlots();

    @Select("SELECT " + SLOT_FIELDS + " FROM lab_slot WHERE device_id = #{deviceId} ORDER BY starts_at, id")
    List<LabSlot> slotsByDevice(@Param("deviceId") long deviceId);

    @Select("""
            SELECT id, device_id, mode, opens_at, starts_at, ends_at, capacity, check_in_grace_ms
            FROM lab_slot
            WHERE mode = 'HOT' AND opens_at < #{now} AND ends_at >= #{minEndsAt}
            ORDER BY id
            """)
    List<LabSlot> activeHotSlots(@Param("now") long now, @Param("minEndsAt") long minEndsAt);

    @Select("SELECT " + SLOT_FIELDS + " FROM lab_slot WHERE id = #{slotId}")
    LabSlot findSlot(@Param("slotId") long slotId);

    @Select("SELECT COUNT(*) FROM lab_slot WHERE device_id = #{deviceId} AND starts_at < #{endsAt} AND ends_at > #{startsAt}")
    int overlaps(@Param("deviceId") long deviceId, @Param("startsAt") long startsAt, @Param("endsAt") long endsAt);

    @Insert("""
            INSERT INTO lab_slot
              (device_id, mode, opens_at, starts_at, ends_at, capacity, remain_quota, check_in_grace_ms)
            VALUES (#{deviceId}, #{mode}, #{opensAt}, #{startsAt}, #{endsAt}, #{capacity}, #{capacity}, #{graceMs})
            """)
    int insertSlot(@Param("deviceId") long deviceId, @Param("mode") Mode mode,
                   @Param("opensAt") long opensAt, @Param("startsAt") long startsAt,
                   @Param("endsAt") long endsAt, @Param("capacity") int capacity, @Param("graceMs") long graceMs);

    @Select("SELECT LAST_INSERT_ID()")
    long lastId();

    @Select("SELECT capacity, remain_quota FROM lab_slot WHERE id = #{slotId}")
    Quota quota(@Param("slotId") long slotId);

    @Update("UPDATE lab_slot SET remain_quota = remain_quota - 1 WHERE id = #{slotId} AND remain_quota > 0")
    int decrement(@Param("slotId") long slotId);

    @Update("UPDATE lab_slot SET remain_quota = remain_quota + 1 WHERE id = #{slotId} AND remain_quota < capacity")
    int increment(@Param("slotId") long slotId);

    @Insert("""
            INSERT INTO lab_request (request_id, slot_id, user_id, status, updated_at)
            VALUES (#{requestId}, #{slotId}, #{userId}, 'PROCESSING', #{now})
            ON DUPLICATE KEY UPDATE request_id = lab_request.request_id
            """)
    int ensureRequest(@Param("requestId") String requestId, @Param("slotId") long slotId,
                      @Param("userId") long userId, @Param("now") long now);

    @Select("SELECT " + REQUEST_FIELDS + " FROM lab_request WHERE request_id = #{requestId} FOR UPDATE")
    Request lockRequest(@Param("requestId") String requestId);

    @Select("SELECT " + REQUEST_FIELDS + " FROM lab_request WHERE request_id = #{requestId}")
    Request request(@Param("requestId") String requestId);

    @Update("""
            UPDATE lab_request SET status = #{status}, booking_id = #{bookingId,jdbcType=BIGINT},
              reason = #{reason,jdbcType=VARCHAR}, updated_at = #{now}
            WHERE request_id = #{requestId}
            """)
    int updateRequest(@Param("requestId") String requestId, @Param("status") Status status,
                      @Param("bookingId") Long bookingId, @Param("reason") String reason, @Param("now") long now);

    /** 命中唯一索引 uk_active_booking(slot_id, active_user_id)，避免扫描历史取消记录。 */
    @Select("SELECT COUNT(*) FROM lab_booking WHERE slot_id = #{slotId} AND active_user_id = #{userId}")
    int hasActive(@Param("slotId") long slotId, @Param("userId") long userId);

    @Insert("""
            INSERT INTO lab_booking (request_id, slot_id, user_id, status, check_in_deadline)
            VALUES (#{requestId}, #{slotId}, #{userId}, 'CONFIRMED', #{deadline})
            """)
    int insertBooking(@Param("requestId") String requestId, @Param("slotId") long slotId,
                      @Param("userId") long userId, @Param("deadline") long deadline);

    @Select("SELECT " + BOOKING_FIELDS + " FROM lab_booking WHERE id = #{id}")
    LabBooking booking(@Param("id") long id);

    @Select("SELECT " + BOOKING_FIELDS + " FROM lab_booking WHERE id = #{id} FOR UPDATE")
    LabBooking lockBooking(@Param("id") long id);

    @Select("""
            SELECT id, request_id, slot_id, user_id, status, check_in_deadline
            FROM lab_booking
            WHERE user_id = #{userId}
            ORDER BY id DESC
            LIMIT #{limit} OFFSET #{offset}
            """)
    List<LabBooking> userBookings(@Param("userId") long userId, @Param("limit") int limit, @Param("offset") int offset);

    @Select("SELECT COUNT(*) FROM lab_booking WHERE user_id = #{userId}")
    long countUserBookings(@Param("userId") long userId);

    @Select("""
            SELECT user_id, request_id
            FROM lab_booking
            WHERE slot_id = #{slotId} AND active_user_id IS NOT NULL
            ORDER BY id
            """)
    List<ActiveBuyer> activeBuyers(@Param("slotId") long slotId);

    @Select("""
            SELECT id, request_id, slot_id, user_id, status, check_in_deadline
            FROM lab_booking WHERE status = 'CONFIRMED' AND check_in_deadline <= #{now}
            ORDER BY check_in_deadline, id LIMIT 100
            """)
    List<LabBooking> dueForCheckIn(@Param("now") long now);

    @Update("""
            UPDATE lab_booking SET status = #{target}
            WHERE id = #{id} AND status = 'CONFIRMED'
            """)
    int moveConfirmed(@Param("id") long id, @Param("target") Status target);

    @Select("SELECT COUNT(*) FROM lab_booking WHERE slot_id = #{slotId} AND active_user_id IS NOT NULL")
    int countActive(@Param("slotId") long slotId);

    @Select("SELECT COUNT(*) FROM lab_booking WHERE slot_id = #{slotId}")
    int countBookings(@Param("slotId") long slotId);

    @Select("SELECT COUNT(*) FROM lab_request WHERE slot_id = #{slotId}")
    int countRequests(@Param("slotId") long slotId);

    @Insert("""
            INSERT INTO lab_outbox (request_id, slot_id, user_id, mode, status, dispatch_status, next_attempt_at, locked_until)
            VALUES (#{requestId}, #{slotId}, #{userId}, #{mode}, #{status}, 'PENDING', #{now}, 0)
            """)
    int addEvent(@Param("requestId") String requestId, @Param("slotId") long slotId,
                 @Param("userId") long userId, @Param("mode") Mode mode,
                 @Param("status") Status status, @Param("now") long now);

    /** 多实例安全认领：FOR UPDATE SKIP LOCKED 跳过其他实例正锁定的行。 */
    @Select("""
            SELECT id, request_id, slot_id, user_id, mode, status
            FROM lab_outbox
            WHERE dispatch_status = 'PENDING' AND next_attempt_at <= #{now} AND locked_until <= #{now}
            ORDER BY id LIMIT #{limit}
            FOR UPDATE SKIP LOCKED
            """)
    List<Event> lockDueEvents(@Param("now") long now, @Param("limit") int limit);

    @Update("UPDATE lab_outbox SET locked_until = #{leaseUntil} WHERE id = #{id} AND dispatch_status = 'PENDING'")
    int leaseEvent(@Param("id") long id, @Param("leaseUntil") long leaseUntil);

    @Update("""
            UPDATE lab_outbox
            SET dispatch_status = 'PUBLISHED', published_at = #{now}, locked_until = 0, last_error = NULL
            WHERE id = #{id} AND dispatch_status = 'PENDING'
            """)
    int markPublished(@Param("id") long id, @Param("now") long now);

    /** 注意 MySQL SET 从左向右求值：先用旧 attempts 判断是否超限与计算退避，再自增 attempts。 */
    @Update("""
            UPDATE lab_outbox
            SET dispatch_status = CASE WHEN attempts + 1 >= #{maxAttempts} THEN 'DEAD' ELSE 'PENDING' END,
                next_attempt_at = #{now} + LEAST(30000, 500 * POW(2, LEAST(attempts, 6))),
                attempts = attempts + 1,
                locked_until = 0,
                last_error = #{error,jdbcType=VARCHAR}
            WHERE id = #{id} AND dispatch_status = 'PENDING'
            """)
    int postponeOrDead(@Param("id") long id, @Param("now") long now,
                       @Param("maxAttempts") int maxAttempts, @Param("error") String error);

    @Select("""
            SELECT id, request_id, slot_id, user_id, mode, status, attempts, last_error
            FROM lab_outbox
            WHERE dispatch_status = 'DEAD'
            ORDER BY id DESC LIMIT 100
            """)
    List<OutboxDeadEvent> deadOutboxEvents();

    @Update("""
            UPDATE lab_outbox
            SET dispatch_status = 'PENDING', attempts = 0, next_attempt_at = #{now}, locked_until = 0, last_error = NULL
            WHERE id = #{id} AND dispatch_status = 'DEAD'
            """)
    int replayDeadOutbox(@Param("id") long id, @Param("now") long now);

    @Select("SELECT COALESCE(SUM(attempts),0) FROM lab_outbox WHERE slot_id = #{slotId}")
    int publishRetries(@Param("slotId") long slotId);

    @Select("SELECT COUNT(*) FROM lab_outbox WHERE slot_id = #{slotId} AND dispatch_status = 'PENDING'")
    int unpublished(@Param("slotId") long slotId);

    @Select("SELECT COUNT(*) FROM lab_outbox WHERE dispatch_status = 'PENDING'")
    long countPendingOutbox();

    @Select("SELECT COUNT(*) FROM lab_outbox WHERE dispatch_status = 'DEAD'")
    long countDeadOutbox();

    @Insert("""
            INSERT INTO lab_notice (event_id, user_id, request_id, status)
            VALUES (#{id}, #{userId}, #{requestId}, #{status})
            ON DUPLICATE KEY UPDATE event_id = lab_notice.event_id
            """)
    int addNotice(Event event);

    @Select("""
            SELECT event_id, request_id, status FROM lab_notice WHERE user_id = #{userId}
            ORDER BY event_id DESC LIMIT 100
            """)
    List<Notice> notices(@Param("userId") long userId);

    @Insert("""
            INSERT INTO lab_dead_letter
              (topic, msg_id, msg_key, payload, error_type, error_message, reconsume_times, created_at)
            VALUES (#{topic}, #{msgId}, #{msgKey}, #{payload}, #{errorType}, #{errorMessage}, #{reconsumeTimes}, #{createdAt})
            """)
    int insertDeadLetter(@Param("topic") String topic, @Param("msgId") String msgId,
                         @Param("msgKey") String msgKey, @Param("payload") String payload,
                         @Param("errorType") String errorType, @Param("errorMessage") String errorMessage,
                         @Param("reconsumeTimes") int reconsumeTimes, @Param("createdAt") long createdAt);

    @Select("""
            SELECT id, topic, msg_id, msg_key, payload, error_type, error_message, reconsume_times, created_at
            FROM lab_dead_letter
            ORDER BY id DESC LIMIT 100
            """)
    List<DeadLetter> deadLetters();
}

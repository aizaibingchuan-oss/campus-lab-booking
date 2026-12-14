package com.campuslab.booking.mapper;

import com.campuslab.booking.entity.LabBooking;
import com.campuslab.booking.store.Models.Event;
import com.campuslab.booking.store.Models.Mode;
import com.campuslab.booking.store.Models.Notice;
import com.campuslab.booking.store.Models.Quota;
import com.campuslab.booking.store.Models.Request;
import com.campuslab.booking.entity.LabSlot;
import com.campuslab.booking.store.Models.Status;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/** 手写条件 SQL 用于并发控制。列的顺序对应 Models 中记录的构造函数。 */
@Mapper
public interface BookingMapper {
    String SLOT_FIELDS = "id, device_id, mode, opens_at, starts_at, ends_at, capacity, check_in_grace_ms";
    String REQUEST_FIELDS = "request_id, slot_id, user_id, status, booking_id, reason, updated_at";
    String BOOKING_FIELDS = "id, request_id, slot_id, user_id, status, check_in_deadline";

    @Select("SELECT " + SLOT_FIELDS + " FROM lab_slot ORDER BY id")
    List<LabSlot> allSlots();

    @Select("SELECT " + SLOT_FIELDS + " FROM lab_slot WHERE id = #{slotId}")
    LabSlot findSlot(long slotId);

    @Select("SELECT " + SLOT_FIELDS + " FROM lab_slot WHERE id = #{slotId} FOR UPDATE")
    LabSlot lockSlot(long slotId);

    @Select("SELECT COUNT(*) FROM lab_slot WHERE device_id = #{deviceId} AND starts_at < #{endsAt} AND ends_at > #{startsAt}")
    int overlaps(long deviceId, long startsAt, long endsAt);

    @Insert("""
            INSERT INTO lab_slot
              (device_id, mode, opens_at, starts_at, ends_at, capacity, remaining, check_in_grace_ms)
            VALUES (#{deviceId}, #{mode}, #{opensAt}, #{startsAt}, #{endsAt}, #{capacity}, #{capacity}, #{graceMs})
            """)
    int insertSlot(long deviceId, Mode mode, long opensAt, long startsAt, long endsAt, int capacity, long graceMs);

    @Select("SELECT LAST_INSERT_ID()")
    long lastId();

    @Select("SELECT capacity, remaining FROM lab_slot WHERE id = #{slotId}")
    Quota quota(long slotId);

    @Update("UPDATE lab_slot SET remaining = remaining - 1 WHERE id = #{slotId} AND remaining > 0")
    int decrement(long slotId);

    @Update("UPDATE lab_slot SET remaining = remaining + 1 WHERE id = #{slotId} AND remaining < capacity")
    int increment(long slotId);

    @Insert("""
            INSERT INTO lab_request (request_id, slot_id, user_id, status, updated_at)
            VALUES (#{requestId}, #{slotId}, #{userId}, 'PROCESSING', #{now})
            ON DUPLICATE KEY UPDATE request_id = lab_request.request_id
            """)
    int ensureRequest(String requestId, long slotId, long userId, long now);

    @Select("SELECT " + REQUEST_FIELDS + " FROM lab_request WHERE request_id = #{requestId} FOR UPDATE")
    Request lockRequest(String requestId);

    @Select("SELECT " + REQUEST_FIELDS + " FROM lab_request WHERE request_id = #{requestId}")
    Request request(String requestId);

    @Update("""
            UPDATE lab_request SET status = #{status}, booking_id = #{bookingId,jdbcType=BIGINT},
              reason = #{reason,jdbcType=VARCHAR}, updated_at = #{now}
            WHERE request_id = #{requestId}
            """)
    int updateRequest(String requestId, Status status, Long bookingId, String reason, long now);

    @Select("SELECT COUNT(*) FROM lab_booking WHERE slot_id = #{slotId} AND user_id = #{userId} AND status IN ('CONFIRMED','CHECKED_IN')")
    int hasActive(long slotId, long userId);

    @Insert("""
            INSERT INTO lab_booking (request_id, slot_id, user_id, status, check_in_deadline)
            VALUES (#{requestId}, #{slotId}, #{userId}, 'CONFIRMED', #{deadline})
            """)
    int insertBooking(String requestId, long slotId, long userId, long deadline);

    @Select("SELECT " + BOOKING_FIELDS + " FROM lab_booking WHERE id = #{id}")
    LabBooking booking(long id);

    @Select("SELECT " + BOOKING_FIELDS + " FROM lab_booking WHERE id = #{id} FOR UPDATE")
    LabBooking lockBooking(long id);

    @Select("""
            SELECT id, request_id, slot_id, user_id, status, check_in_deadline
            FROM lab_booking WHERE status = 'CONFIRMED' AND check_in_deadline <= #{now}
            ORDER BY check_in_deadline, id LIMIT 100
            """)
    List<LabBooking> dueForCheckIn(long now);

    @Update("""
            UPDATE lab_booking SET status = #{target}
            WHERE id = #{id} AND status = 'CONFIRMED'
            """)
    int moveConfirmed(long id, Status target);

    @Select("SELECT COUNT(*) FROM lab_booking WHERE slot_id = #{slotId} AND status IN ('CONFIRMED','CHECKED_IN')")
    int countActive(long slotId);

    @Select("SELECT COUNT(*) FROM lab_booking WHERE slot_id = #{slotId}")
    int countBookings(long slotId);

    @Select("SELECT COUNT(*) FROM lab_request WHERE slot_id = #{slotId}")
    int countRequests(long slotId);

    @Insert("""
            INSERT INTO lab_outbox (request_id, slot_id, user_id, mode, status, next_attempt_at)
            VALUES (#{requestId}, #{slotId}, #{userId}, #{mode}, #{status}, #{now})
            """)
    int addEvent(String requestId, long slotId, long userId, Mode mode, Status status, long now);

    @Select("""
            SELECT id, request_id, slot_id, user_id, mode, status
            FROM lab_outbox WHERE published_at IS NULL AND next_attempt_at <= #{now}
            ORDER BY id LIMIT 100
            """)
    List<Event> dueEvents(long now);

    @Update("UPDATE lab_outbox SET published_at = #{now} WHERE id = #{id} AND published_at IS NULL")
    int markPublished(long id, long now);

    @Update("""
            UPDATE lab_outbox SET attempts = attempts + 1,
              next_attempt_at = #{now} + LEAST(30000, 500 * POW(2, LEAST(attempts, 6)))
            WHERE id = #{id} AND published_at IS NULL
            """)
    int postpone(long id, long now);

    @Select("SELECT COALESCE(SUM(attempts),0) FROM lab_outbox WHERE slot_id = #{slotId}")
    int publishRetries(long slotId);

    @Select("SELECT COUNT(*) FROM lab_outbox WHERE slot_id = #{slotId} AND published_at IS NULL")
    int unpublished(long slotId);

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
    List<Notice> notices(long userId);
}

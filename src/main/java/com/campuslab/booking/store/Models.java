package com.campuslab.booking.store;

/** SQL 结果、消息与运维报告采用不可变记录。时间字段统一为 Unix 毫秒。 */
public final class Models {
    private Models() {
    }

    public enum Mode { NORMAL, HOT }
    public enum Status { PROCESSING, PENDING, CONFIRMED, CHECKED_IN, CANCELLED, NO_SHOW, FAILED }

    public record Request(String requestId, long slotId, long userId, Status status,
                          Long bookingId, String reason, long updatedAt) {}
    public record Command(String requestId, long slotId, long userId, long submittedAt) {}
    public record Event(long id, String requestId, long slotId, long userId, Mode mode, Status status) {}
    public record Notice(long eventId, String requestId, Status status) {}
    public record Quota(int capacity, int remainQuota) {}
    public record ActiveBuyer(long userId, String requestId) {}
    public record OutboxDeadEvent(long id, String requestId, long slotId, long userId, Mode mode,
                                  Status status, int attempts, String lastError) {}
    public record DeadLetter(long id, String topic, String msgId, String msgKey, String payload,
                             String errorType, String errorMessage, int reconsumeTimes, long createdAt) {}
    public record ReconcileReport(long slotId, boolean consistent, int capacity, int mysqlRemaining,
                                  Integer redisRemaining, int mysqlActiveCount, int redisBuyerCount,
                                  int redisPendingCount, String summary) {}
}

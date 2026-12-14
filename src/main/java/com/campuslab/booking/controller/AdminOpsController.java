package com.campuslab.booking.controller;

import com.campuslab.booking.mapper.BookingMapper;
import com.campuslab.booking.store.Models.DeadLetter;
import com.campuslab.booking.store.Models.OutboxDeadEvent;
import com.campuslab.booking.web.ApiProblem;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 管理员运维接口：查看与重放 Outbox 死信事件、排查 MQ 消费死信。 */
@RestController
@RequestMapping("/api/admin")
@SecurityRequirement(name = "bearerAuth")
public class AdminOpsController {
    private final BookingMapper store;

    public AdminOpsController(BookingMapper store) {
        this.store = store;
    }

    @Operation(summary = "查询达到最大重试上限的 Outbox 死信事件")
    @GetMapping("/outbox/dead")
    public List<OutboxDeadEvent> deadOutboxEvents() {
        return store.deadOutboxEvents();
    }

    @Operation(summary = "手工重放单条 Outbox 死信事件")
    @PostMapping("/outbox/{id}/replay")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void replayDeadOutbox(@PathVariable("id") long id) {
        if (store.replayDeadOutbox(id, System.currentTimeMillis()) != 1) {
            throw ApiProblem.missing("OUTBOX_DEAD_EVENT_NOT_FOUND");
        }
    }

    @Operation(summary = "查询 RocketMQ 消费死信落库记录")
    @GetMapping("/dlq")
    public List<DeadLetter> deadLetters() {
        return store.deadLetters();
    }
}

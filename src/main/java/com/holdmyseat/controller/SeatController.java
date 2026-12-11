package com.holdmyseat.controller;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.holdmyseat.exception.ApiException;
import com.holdmyseat.service.SeatService;

@RestController
public class SeatController {
    private final SeatService seats;

    public SeatController(SeatService seats) {
        this.seats = seats;
    }

    @GetMapping("/seats")
    public List<SeatService.SeatView> getSeats(
            @RequestHeader(value = "X-User-Id", required = false) String userId) {
        return seats.getSeats(userId);
    }

    @PostMapping("/holds")
    public ResponseEntity<SeatService.HoldResponse> hold(
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestBody(required = false) HoldRequest request) {
        if (request == null) throw new ApiException(400, "Request body is required");
        return ResponseEntity.status(HttpStatus.CREATED).body(seats.hold(request.seatIds(), userId));
    }

    @PostMapping("/holds/{holdId}/confirm")
    public ResponseEntity<Void> confirm(
            @PathVariable String holdId,
            @RequestHeader(value = "X-User-Id", required = false) String userId) {
        seats.confirm(holdId, userId);
        return ResponseEntity.ok().build();
    }

    @DeleteMapping("/holds/{holdId}")
    public ResponseEntity<Void> cancel(
            @PathVariable String holdId,
            @RequestHeader(value = "X-User-Id", required = false) String userId) {
        seats.cancel(holdId, userId);
        return ResponseEntity.noContent().build();
    }

    public record HoldRequest(List<String> seatIds) {}
}

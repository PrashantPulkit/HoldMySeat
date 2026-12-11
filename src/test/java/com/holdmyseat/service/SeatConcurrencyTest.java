package com.holdmyseat.service;

import static org.junit.jupiter.api.Assertions.*;

import com.holdmyseat.entity.Seat;
import com.holdmyseat.exception.ApiException;
import com.holdmyseat.repository.SeatRepository;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:seat-concurrency;DB_CLOSE_DELAY=-1",
            "spring.jpa.hibernate.ddl-auto=create-drop"
        })
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SeatConcurrencyTest {
    @Autowired private SeatService seatService;
    @Autowired private SeatRepository seatRepository;

    @Test
    void onlyOneConcurrentRequestCanHoldTheSameSeat() throws Exception {
        Seat target = seatRepository.findAll().stream()
                .filter(seat -> seat.getRow().equals("A") && seat.getNumber() == 1)
                .findFirst()
                .orElseThrow();
        assertEquals("AVAILABLE", target.getStatus());

        int requestCount = 20;
        ExecutorService executor = Executors.newFixedThreadPool(requestCount);
        CountDownLatch ready = new CountDownLatch(requestCount);
        CountDownLatch start = new CountDownLatch(1);
        Queue<HoldAttempt> successfulHolds = new ConcurrentLinkedQueue<>();
        List<Future<HoldAttempt>> requests = new ArrayList<>();
        try {
            for (int index = 0; index < requestCount; index++) {
                String userId = "concurrent-user-" + index;
                requests.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting to start concurrent requests");
                    }
                    try {
                        SeatService.HoldResponse hold = seatService.hold(List.of(target.getId()), userId);
                        HoldAttempt attempt = new HoldAttempt(201, hold.holdId(), userId);
                        successfulHolds.add(attempt);
                        return attempt;
                    } catch (ApiException exception) {
                        return new HoldAttempt(exception.getStatus(), null, userId);
                    }
                }));
            }

            assertTrue(ready.await(10, TimeUnit.SECONDS), "All requests should be ready before starting");
            start.countDown();
            List<HoldAttempt> results = new ArrayList<>();
            for (Future<HoldAttempt> request : requests) {
                results.add(request.get(30, TimeUnit.SECONDS));
            }

            assertEquals(1, results.stream().filter(result -> result.status() == 201).count());
            assertEquals(requestCount - 1,
                    results.stream().filter(result -> result.status() == 409).count());
        } finally {
            start.countDown();
            executor.shutdownNow();
            for (HoldAttempt hold : successfulHolds) {
                seatService.cancel(hold.holdId(), hold.userId());
            }
        }
    }

    private record HoldAttempt(int status, String holdId, String userId) {}
}

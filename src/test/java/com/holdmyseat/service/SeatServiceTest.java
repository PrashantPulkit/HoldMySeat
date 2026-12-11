package com.holdmyseat.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.holdmyseat.entity.*;
import com.holdmyseat.exception.ApiException;
import com.holdmyseat.repository.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class SeatServiceTest {
    @Mock SeatRepository seatRepository;
    @Mock HoldRepository holdRepository;
    @Captor ArgumentCaptor<Iterable<Seat>> deletedSeats;

    @Test
    void normalizesTheSuppliedInventoryWithoutInventingAmbiguousSeats() throws Exception {
        SeatService service = new SeatService(seatRepository, holdRepository);
        Path seatsFile = Path.of("src", "main", "java", "com", "holdmyseat", "repository", "seats.json")
                .toAbsolutePath();
        ReflectionTestUtils.setField(service, "seatsFile", seatsFile.toString());
        when(seatRepository.findAll()).thenReturn(List.of());
        when(holdRepository.findAll()).thenReturn(List.of());
        AtomicReference<List<Seat>> savedSeats = new AtomicReference<>();
        when(seatRepository.saveAll(any())).thenAnswer(invocation -> {
            Iterable<Seat> seats = invocation.getArgument(0);
            List<Seat> saved = new ArrayList<>();
            seats.forEach(saved::add);
            savedSeats.set(saved);
            return saved;
        });

        service.initializeSeats();

        Map<String, Seat> imported = new HashMap<>();
        savedSeats.get().forEach(seat -> imported.put(seat.getRow() + seat.getNumber(), seat));
        Set<String> expectedPositions = Set.of(
                "A1", "A2", "A3", "A4", "A5", "A6", "A7", "A8",
                "B1", "B2", "B3", "B4", "B5", "B6", "B7", "B8",
                "C1", "C2", "C3", "C4", "C5", "C6", "C7", "C8",
                "D1", "D2", "D3", "D4", "D5", "D7", "D8", "D9");
        assertEquals(expectedPositions, imported.keySet());
        assertEquals(32, imported.size());
        assertEquals("B2", imported.get("B2").getSourceId());
        assertEquals("AVAILABLE", imported.get("B2").getStatus());
        assertEquals("C2", imported.get("B8").getSourceId());
        assertEquals("BOOKED", imported.get("B8").getStatus());
        assertEquals("C2", imported.get("C2").getSourceId());
        assertNotEquals(imported.get("B8").getId(), imported.get("C2").getId());
        assertDoesNotThrow(() -> UUID.fromString(imported.get("B8").getId()));
        assertDoesNotThrow(() -> UUID.fromString(imported.get("C2").getId()));
        assertEquals("BOOKED", imported.get("A7").getStatus());
        assertEquals("UNAVAILABLE", imported.get("B6").getStatus());
        assertEquals("AVAILABLE", imported.get("C5").getStatus());
        assertEquals("AVAILABLE", imported.get("C4").getStatus());
        assertEquals("D-1", imported.get("D1").getSourceId());
        assertEquals(" D3 ", imported.get("D3").getSourceId());
        assertEquals("D9", imported.get("D9").getSourceId());
        assertEquals("AVAILABLE", imported.get("D9").getStatus());
        assertFalse(imported.containsKey("D6"));
        assertFalse(imported.containsKey("E1"));
        assertEquals(4, imported.get("B4").getNumber());
        assertEquals(new BigDecimal("550"), imported.get("A2").getPrice());
        assertEquals(new BigDecimal("500"), imported.get("A5").getPrice());
        assertEquals(new BigDecimal("400"), imported.get("B4").getPrice());
        assertEquals(new BigDecimal("350"), imported.get("C4").getPrice());
        assertEquals(new BigDecimal("200.00"), imported.get("D2").getPrice());
        assertEquals(new BigDecimal("200.00"), imported.get("D9").getPrice());
        verify(seatRepository).deleteAll(deletedSeats.capture());
        List<Seat> stale = new ArrayList<>();
        deletedSeats.getValue().forEach(stale::add);
        assertTrue(stale.isEmpty());
    }

    @Test
    void treatsMissingSeatPositionsAsRowBoundaries() {
        SeatService service = new SeatService(seatRepository, holdRepository);
        Seat seat2 = new Seat("B2", "B", 2, "AVAILABLE", BigDecimal.valueOf(400));
        Seat seat3 = new Seat("B3", "B", 3, "AVAILABLE", BigDecimal.valueOf(400));
        Seat seat4 = new Seat("B4", "B", 4, "AVAILABLE", BigDecimal.valueOf(400));
        when(holdRepository.findAll()).thenReturn(List.of());
        when(seatRepository.findAllLocked(List.of("B3"))).thenReturn(List.of(seat3));
        when(seatRepository.findAll()).thenReturn(List.of(seat2, seat3, seat4));

        ApiException error = assertThrows(ApiException.class, () -> service.hold(List.of("B3"), "user-1"));

        assertEquals(400, error.getStatus());
        assertEquals("This would leave seat B2 alone", error.getMessage());
        verify(holdRepository, never()).save(any());
    }

    @Test
    void createsHoldForAvailableSeatAndReturnsItsExpiry() {
        SeatService service = new SeatService(seatRepository, holdRepository);
        Seat seat1 = new Seat("A1", "A", 1, "AVAILABLE", BigDecimal.valueOf(500));
        Seat seat2 = new Seat("A2", "A", 2, "AVAILABLE", BigDecimal.valueOf(500));
        Seat seat3 = new Seat("A3", "A", 3, "AVAILABLE", BigDecimal.valueOf(500));
        when(holdRepository.findAll()).thenReturn(List.of());
        when(seatRepository.findAllLocked(List.of("A1"))).thenReturn(List.of(seat1));
        when(seatRepository.findAll()).thenReturn(List.of(seat1, seat2, seat3));

        SeatService.HoldResponse response = service.hold(List.of("A1"), "user-1");

        Instant expiry = Instant.parse(response.expiresAt());
        assertTrue(expiry.isAfter(Instant.now().plusSeconds(110)));
        assertTrue(expiry.isBefore(Instant.now().plusSeconds(121)));
        ArgumentCaptor<Hold> savedHold = ArgumentCaptor.forClass(Hold.class);
        verify(holdRepository).save(savedHold.capture());
        assertEquals(List.of("A1"), savedHold.getValue().getSeatIds());
        assertEquals("user-1", savedHold.getValue().getUserId());
    }

    @Test
    void rejectsWholeBatchWhenOneRequestedSeatIsBooked() {
        SeatService service = new SeatService(seatRepository, holdRepository);
        Seat available = new Seat("A1", "A", 1, "AVAILABLE", BigDecimal.valueOf(500));
        Seat booked = new Seat("A2", "A", 2, "BOOKED", BigDecimal.valueOf(500));
        when(holdRepository.findAll()).thenReturn(List.of());
        when(seatRepository.findAllLocked(List.of("A1", "A2"))).thenReturn(List.of(available, booked));

        ApiException error = assertThrows(ApiException.class,
                () -> service.hold(List.of("A1", "A2"), "user-1"));

        assertEquals(409, error.getStatus());
        verify(holdRepository, never()).save(any());
    }

    @Test
    void doesNotRejectAnUnrelatedHoldForAnExistingLonelySeat() {
        SeatService service = new SeatService(seatRepository, holdRepository);
        Seat a1 = new Seat("A1", "A", 1, "BOOKED", BigDecimal.valueOf(500));
        Seat a2 = new Seat("A2", "A", 2, "AVAILABLE", BigDecimal.valueOf(500));
        Seat a3 = new Seat("A3", "A", 3, "BOOKED", BigDecimal.valueOf(500));
        Seat b1 = new Seat("B1", "B", 1, "AVAILABLE", BigDecimal.valueOf(400));
        Seat b2 = new Seat("B2", "B", 2, "AVAILABLE", BigDecimal.valueOf(400));
        Seat b3 = new Seat("B3", "B", 3, "AVAILABLE", BigDecimal.valueOf(400));
        when(holdRepository.findAll()).thenReturn(List.of());
        when(seatRepository.findAllLocked(List.of("B1"))).thenReturn(List.of(b1));
        when(seatRepository.findAll()).thenReturn(List.of(a1, a2, a3, b1, b2, b3));

        assertDoesNotThrow(() -> service.hold(List.of("B1"), "user-1"));

        verify(holdRepository).save(any(Hold.class));
    }
}

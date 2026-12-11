package com.holdmyseat.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.holdmyseat.entity.*;
import com.holdmyseat.exception.ApiException;
import com.holdmyseat.repository.*;
import java.math.BigDecimal;
import java.nio.file.*;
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
        when(seatRepository.findAll()).thenReturn(List.of(
                new Seat("B8", "B", 8, "AVAILABLE", new BigDecimal("400")),
                new Seat("C4", "C", 4, "BOOKED", new BigDecimal("300"))));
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
        savedSeats.get().forEach(seat -> imported.put(seat.getId(), seat));
        Set<String> expectedIds = Set.of(
                "A1", "A2", "A3", "A4", "A5", "A6", "A7", "A8",
                "B1", "B3", "B4", "B5", "B6", "B7",
                "C1", "C2", "C3", "C5", "C6", "C7", "C8",
                "D1", "D2", "D3", "D4", "D5", "D6", "D7", "D8");
        assertEquals(expectedIds, imported.keySet());
        assertFalse(imported.containsKey("B2"));
        assertFalse(imported.containsKey("C4"));
        assertFalse(imported.containsKey("D9"));
        assertFalse(imported.containsKey("E1"));
        assertEquals("BOOKED", imported.get("A7").getStatus());
        assertEquals("UNAVAILABLE", imported.get("B6").getStatus());
        assertEquals("AVAILABLE", imported.get("C5").getStatus());
        assertEquals(4, imported.get("B4").getNumber());
        assertEquals(new BigDecimal("550"), imported.get("A2").getPrice());
        assertEquals(new BigDecimal("500"), imported.get("A5").getPrice());
        assertEquals(new BigDecimal("400"), imported.get("B4").getPrice());
        assertEquals(new BigDecimal("200.00"), imported.get("D2").getPrice());
        verify(seatRepository).deleteAll(deletedSeats.capture());
        List<Seat> stale = new ArrayList<>();
        deletedSeats.getValue().forEach(stale::add);
        assertEquals(Set.of("B8", "C4"), new HashSet<>(stale.stream().map(Seat::getId).toList()));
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
}

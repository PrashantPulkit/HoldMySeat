package com.holdmyseat.service;

import com.fasterxml.jackson.databind.*;
import com.holdmyseat.entity.*;
import com.holdmyseat.exception.ApiException;
import com.holdmyseat.repository.*;
import jakarta.annotation.PostConstruct;
import jakarta.transaction.Transactional;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class SeatService {
    private static final long HOLD_MILLIS = 2 * 60 * 1000L;
    private static final Logger log = LoggerFactory.getLogger(SeatService.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final SeatRepository seatRepository;
    private final HoldRepository holdRepository;

    @Value("${holdmyseat.seats}")
    private String seatsFile;

    public SeatService(SeatRepository seatRepository, HoldRepository holdRepository) {
        this.seatRepository = seatRepository;
        this.holdRepository = holdRepository;
    }

    @PostConstruct
    public void initializeSeats() throws Exception {
        JsonNode root = objectMapper.readTree(Path.of(seatsFile).toFile());
        Map<String, ImportedSeat> importedSeats = new LinkedHashMap<>();
        Set<String> conflictingIds = new HashSet<>();
        for (JsonNode rowNode : root.path("rows")) {
            String row = rowNode.path("row").asText("").trim().toUpperCase(Locale.ROOT);
            if (!row.matches("[A-D]")) {
                log.warn("Skipping unknown seat row '{}'", row);
                continue;
            }
            BigDecimal basePrice = parsePrice(rowNode.get("basePrice"));
            if (basePrice == null) {
                BigDecimal basePricePaise = parsePrice(rowNode.get("basePricePaise"));
                if (basePricePaise != null) basePrice = basePricePaise.movePointLeft(2);
            }
            if (basePrice == null) {
                log.warn("Skipping row {} because it has no valid base price", row);
                continue;
            }

            for (JsonNode node : rowNode.path("seats")) {
                Integer number = parseSeatNumber(node.get("seat"));
                if (number == null || number < 1 || number > 8) {
                    log.warn("Skipping invalid seat position in row {}: {}", row, node);
                    continue;
                }

                String id = row + number;
                JsonNode idNode = node.get("id");
                String rawId = idNode == null || idNode.isNull() ? "" : idNode.asText();
                String sourceId = rawId.trim().toUpperCase(Locale.ROOT);
                if (!id.equals(sourceId) || !rawId.equals(sourceId)) {
                    log.warn("Normalizing seat id '{}' to {} from its row and seat number", rawId, id);
                }

                BigDecimal price = parsePrice(node.get("price"));
                if (price == null) {
                    price = basePrice;
                    if (node.hasNonNull("price")) {
                        log.warn("Ignoring invalid price for {}; using row {} base price", id, row);
                    }
                }
                String status = initialStatus(node);
                if (conflictingIds.contains(id)) continue;

                ImportedSeat candidate = new ImportedSeat(id, row, number, status, price);
                ImportedSeat existing = importedSeats.putIfAbsent(id, candidate);
                if (existing != null && sameSeatData(existing, candidate)) {
                    log.warn("Ignoring duplicate seat record for {}", id);
                } else if (existing != null) {
                    importedSeats.remove(id);
                    conflictingIds.add(id);
                    log.warn("Excluding {} because its duplicate records conflict", id);
                }
            }

            int declaredCount = rowNode.path("seatCount").asInt(-1);
            long importedCount = importedSeats.values().stream().filter(seat -> seat.row().equals(row)).count();
            if (declaredCount >= 0 && declaredCount != importedCount) {
                log.warn("Row {} declares {} seats; {} unambiguous seat records were imported",
                        row, declaredCount, importedCount);
            }
        }

        Map<String, Seat> existingSeats = new HashMap<>();
        seatRepository.findAll().forEach(seat -> existingSeats.put(seat.getId(), seat));
        List<Seat> staleSeats = existingSeats.values().stream()
                .filter(seat -> !importedSeats.containsKey(seat.getId()))
                .toList();
        seatRepository.deleteAll(staleSeats);

        List<Seat> normalizedSeats = new ArrayList<>();
        for (ImportedSeat imported : importedSeats.values()) {
            Seat existing = existingSeats.get(imported.id());
            String status = existing != null && "BOOKED".equals(existing.getStatus())
                    ? "BOOKED" : imported.status();
            normalizedSeats.add(new Seat(imported.id(), imported.row(), imported.number(), status, imported.price()));
        }
        seatRepository.saveAll(normalizedSeats);
        clearExpiredHolds();
    }

    private boolean sameSeatData(ImportedSeat first, ImportedSeat second) {
        return first.status().equals(second.status()) && first.price().compareTo(second.price()) == 0;
    }

    @Transactional
    public List<SeatView> getSeats(String userId) {
        clearExpiredHolds();
        List<SeatView> result = new ArrayList<>();
        for (Seat seat : seatRepository.findAll()) {
            String state = "available";
            Hold hold = findHoldForSeat(seat.getId());
            if ("BOOKED".equals(seat.getStatus())) state = "booked";
            else if (hold != null) state = hold.getUserId().equals(userId) ? "held_me" : "held_other";
            else if (!"AVAILABLE".equals(seat.getStatus())) state = "unavailable";
            result.add(new SeatView(seat.getId(), seat.getRow(), seat.getNumber(), state, seat.getPrice()));
        }
        return result;
    }

    @Transactional
    public HoldResponse hold(List<String> seatIds, String userId) {
        if (userId == null || userId.isBlank()) throw new ApiException(400, "X-User-Id header is required");
        if (seatIds == null || seatIds.isEmpty() || seatIds.size() > 4)
            throw new ApiException(400, "You must hold between 1 and 4 seats");
        if (seatIds.stream().distinct().count() != seatIds.size())
            throw new ApiException(400, "Duplicate seat IDs are not allowed");

        clearExpiredHolds();
        List<Seat> seats = seatRepository.findAllLocked(seatIds);
        if (seats.size() != seatIds.size()) {
            throw new ApiException(400, "Seat " + seatIds.stream()
                    .filter(id -> seats.stream().noneMatch(seat -> seat.getId().equals(id)))
                    .findFirst().orElse("unknown") + " does not exist");
        }

        for (Seat seat : seats) {
            if (!"AVAILABLE".equals(seat.getStatus()) || findHoldForSeat(seat.getId()) != null)
                throw new ApiException(409, "Seat " + seat.getId() + " is already held or booked");
        }

        String lonely = findLonelySeatCreatedByHold(seatIds);
        if (lonely != null) throw new ApiException(400, "This would leave seat " + lonely + " alone");

        Instant expiresAt = Instant.now().plusMillis(HOLD_MILLIS);
        Hold hold = new Hold(UUID.randomUUID().toString(), userId, expiresAt, List.copyOf(seatIds));
        holdRepository.save(hold);
        return new HoldResponse(hold.getId(), expiresAt.toString());
    }

    @Transactional
    public void confirm(String holdId, String userId) {
        if (userId == null || userId.isBlank()) throw new ApiException(400, "X-User-Id header is required");
        clearExpiredHolds();
        Hold hold = holdRepository.findById(holdId).orElseThrow(() -> new ApiException(410, "Hold has expired"));
        if (!hold.getUserId().equals(userId)) throw new ApiException(403, "This hold belongs to another user");

        List<Seat> seats = seatRepository.findAllLocked(hold.getSeatIds());
        for (Seat seat : seats) seat.setStatus("BOOKED");
        seatRepository.saveAll(seats);
        holdRepository.delete(hold);
    }

    @Transactional
    public void cancel(String holdId, String userId) {
        if (userId == null || userId.isBlank()) throw new ApiException(400, "X-User-Id header is required");
        clearExpiredHolds();
        Hold hold = holdRepository.findById(holdId).orElseThrow(() -> new ApiException(410, "Hold has expired"));
        if (!hold.getUserId().equals(userId)) throw new ApiException(403, "This hold belongs to another user");
        holdRepository.delete(hold);
    }

    private Hold findHoldForSeat(String seatId) {
        Instant now = Instant.now();
        return holdRepository.findAll().stream()
                .filter(hold -> hold.getExpiresAt().isAfter(now) && hold.getSeatIds().contains(seatId))
                .findFirst().orElse(null);
    }

    private void clearExpiredHolds() {
        Instant now = Instant.now();
        holdRepository.findAll().stream()
                .filter(hold -> hold.getExpiresAt().isBefore(now))
                .forEach(holdRepository::delete);
    }

    private String findLonelySeatCreatedByHold(List<String> requested) {
        List<Seat> inventory = seatRepository.findAll();
        Map<String, Set<Integer>> positionsByRow = new HashMap<>();
        Set<String> baseTaken = new HashSet<>();
        for (Seat seat : inventory) {
            positionsByRow.computeIfAbsent(seat.getRow(), row -> new HashSet<>()).add(seat.getNumber());
            if ("BOOKED".equals(seat.getStatus()) || findHoldForSeat(seat.getId()) != null)
                baseTaken.add(seat.getId());
        }
        Set<String> afterTaken = new HashSet<>(baseTaken);
        afterTaken.addAll(requested);

        for (Seat seat : inventory) {
            String id = seat.getId();
            if (!"AVAILABLE".equals(seat.getStatus()) || baseTaken.contains(id) || afterTaken.contains(id)) continue;
            if (!lonely(seat, baseTaken, positionsByRow) && lonely(seat, afterTaken, positionsByRow)) return id;
        }
        return null;
    }

    private boolean lonely(Seat seat, Set<String> taken, Map<String, Set<Integer>> positionsByRow) {
        String row = seat.getRow();
        int number = seat.getNumber();
        Set<Integer> positions = positionsByRow.getOrDefault(row, Set.of());
        boolean leftTaken = !positions.contains(number - 1) || taken.contains(row + (number - 1));
        boolean rightTaken = !positions.contains(number + 1) || taken.contains(row + (number + 1));
        return leftTaken && rightTaken;
    }

    private Integer parseSeatNumber(JsonNode node) {
        if (node == null || node.isNull()) return null;
        try {
            return Integer.valueOf(node.asText());
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private BigDecimal parsePrice(JsonNode node) {
        if (node == null || node.isNull()) return null;
        try {
            String value = node.asText().replace("₹", "").replace(",", "").trim();
            BigDecimal price = new BigDecimal(value);
            return price.signum() >= 0 ? price : null;
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private String initialStatus(JsonNode node) {
        String rawStatus = node.path("status").asText("AVAILABLE").trim();
        String status = rawStatus.toUpperCase(Locale.ROOT);
        if (!status.equals(rawStatus)) {
            log.warn("Normalizing seat status '{}' to {}", rawStatus, status);
        }
        return switch (status) {
            case "SOLD", "BOOKED" -> "BOOKED";
            case "BROKEN" -> "UNAVAILABLE";
            case "HOLD" -> {
                try {
                    Instant expiry = java.time.OffsetDateTime.parse(node.path("holdExpiresAt").asText())
                            .toInstant();
                    if (expiry.isAfter(Instant.now())) {
                        log.warn("Importing active source hold as unavailable: {}", node);
                        yield "UNAVAILABLE";
                    }
                    log.warn("Importing expired source hold as available: {}", node);
                    yield "AVAILABLE";
                } catch (java.time.DateTimeException exception) {
                    log.warn("Importing source hold with invalid expiry as unavailable: {}", node);
                    yield "UNAVAILABLE";
                }
            }
            case "AVAILABLE" -> "AVAILABLE";
            default -> {
                log.warn("Treating unknown seat status '{}' as unavailable: {}", status, node);
                yield "UNAVAILABLE";
            }
        };
    }

    private record ImportedSeat(String id, String row, int number, String status, BigDecimal price) {}
    public record SeatView(String id, String row, int number, String state, BigDecimal price) {}
    public record HoldResponse(String holdId, String expiresAt) {}
}

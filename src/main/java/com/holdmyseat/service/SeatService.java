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

            int declaredCount = rowNode.path("seatCount").asInt(8);
            Map<Integer, ImportedSeat> rowSeats = new LinkedHashMap<>();
            for (JsonNode node : rowNode.path("seats")) {
                JsonNode idNode = node.get("id");
                if (idNode == null || idNode.isNull() || idNode.asText().isBlank()) {
                    log.warn("Skipping seat with missing or empty ID in row {}: {}", row, node);
                    continue;
                }
                String sourceId = idNode.asText();
                Integer number = parseSeatNumber(node.get("seat"));
                if (number == null || number < 1) {
                    log.warn("Skipping invalid seat position in row {}: {}", row, node);
                    continue;
                }

                String positionId = row + number;
                ImportedSeat duplicate = rowSeats.get(number);
                if (duplicate != null && !sourceId.trim().equalsIgnoreCase(positionId)) {
                    List<Integer> missing = new ArrayList<>();
                    for (int candidate = 1; candidate <= declaredCount; candidate++) {
                        if (!rowSeats.containsKey(candidate)) missing.add(candidate);
                    }
                    if (missing.size() == 1) {
                        number = missing.get(0);
                        positionId = row + number;
                        log.warn("Moving mismatched seat ID '{}' from duplicate position {} to missing position {}",
                                sourceId, row + duplicate.number(), positionId);
                    }
                }

                BigDecimal price = parsePrice(node.get("price"));
                if (price == null) {
                    price = basePrice;
                    if (node.hasNonNull("price")) {
                        log.warn("Ignoring invalid price for {}; using row {} base price", positionId, row);
                    }
                }
                String status = initialStatus(node);
                ImportedSeat candidate = new ImportedSeat(sourceId, row, number, status, price);
                ImportedSeat previous = rowSeats.put(number, candidate);
                if (previous != null) {
                    log.warn("Replacing earlier {} record with later source entry '{}'", positionId, sourceId);
                }
            }

            rowSeats.forEach((number, seat) -> importedSeats.put(row + number, seat));
            long importedCount = rowSeats.size();
            int highestPosition = rowSeats.keySet().stream().mapToInt(Integer::intValue).max().orElse(0);
            if (declaredCount != importedCount || highestPosition > declaredCount) {
                log.warn("Row {} declares {} seats; imported {} records through position {}",
                        row, declaredCount, importedCount, highestPosition);
            }
        }

        Map<String, Seat> existingSeats = new HashMap<>();
        Map<String, Seat> existingByPosition = new HashMap<>();
        seatRepository.findAll().forEach(seat -> existingSeats.put(seat.getId(), seat));
        existingSeats.values().forEach(seat ->
                existingByPosition.putIfAbsent(seat.getRow() + seat.getNumber(), seat));
        List<Seat> normalizedSeats = new ArrayList<>();
        Set<String> retainedIds = new HashSet<>();
        for (Map.Entry<String, ImportedSeat> entry : importedSeats.entrySet()) {
            ImportedSeat imported = entry.getValue();
            Seat existing = existingByPosition.get(entry.getKey());
            if (existing == null) {
                existing = new Seat(UUID.randomUUID().toString(), imported.sourceId(), imported.row(),
                        imported.number(), imported.status(), imported.price());
            } else {
                existing.setSourceId(imported.sourceId());
                existing.setRow(imported.row());
                existing.setNumber(imported.number());
                if (!"BOOKED".equals(existing.getStatus())) existing.setStatus(imported.status());
                existing.setPrice(imported.price());
            }
            normalizedSeats.add(existing);
            retainedIds.add(existing.getId());
        }
        List<Seat> staleSeats = existingSeats.values().stream()
                .filter(seat -> !retainedIds.contains(seat.getId()))
                .toList();
        seatRepository.deleteAll(staleSeats);
        seatRepository.saveAll(normalizedSeats);
        clearExpiredHolds();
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
            result.add(new SeatView(seat.getId(), seat.getSourceId(), seat.getRow(), seat.getNumber(),
                    state, seat.getPrice()));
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
                throw new ApiException(409, "Seat " + seat.getSourceId() + " is already held or booked");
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
        Map<String, Map<Integer, Seat>> seatsByRow = new HashMap<>();
        Set<String> baseTaken = new HashSet<>();
        for (Seat seat : inventory) {
            seatsByRow.computeIfAbsent(seat.getRow(), row -> new HashMap<>()).put(seat.getNumber(), seat);
            if ("BOOKED".equals(seat.getStatus()) || findHoldForSeat(seat.getId()) != null)
                baseTaken.add(seat.getId());
        }
        Set<String> afterTaken = new HashSet<>(baseTaken);
        afterTaken.addAll(requested);

        for (Seat seat : inventory) {
            String id = seat.getId();
            if (!"AVAILABLE".equals(seat.getStatus()) || baseTaken.contains(id) || afterTaken.contains(id)) continue;
            if (!lonely(seat, baseTaken, seatsByRow) && lonely(seat, afterTaken, seatsByRow)) {
                return seat.getSourceId();
            }
        }
        return null;
    }

    private boolean lonely(Seat seat, Set<String> taken, Map<String, Map<Integer, Seat>> seatsByRow) {
        String row = seat.getRow();
        int number = seat.getNumber();
        Map<Integer, Seat> rowSeats = seatsByRow.getOrDefault(row, Map.of());
        Seat left = rowSeats.get(number - 1);
        Seat right = rowSeats.get(number + 1);
        boolean leftTaken = left == null || taken.contains(left.getId());
        boolean rightTaken = right == null || taken.contains(right.getId());
        return leftTaken && rightTaken;
    }

    private Integer parseSeatNumber(JsonNode node) {
        if (node == null || node.isNull()) return null;
        try {
            return Integer.valueOf(node.asText().trim());
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private BigDecimal parsePrice(JsonNode node) {
        if (node == null || node.isNull()) return null;
        try {
            String value = node.asText().replaceAll("[^0-9.\\-]", "");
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

    private record ImportedSeat(String sourceId, String row, int number, String status, BigDecimal price) {}
    public record SeatView(String id, String sourceId, String row, int number, String state, BigDecimal price) {}
    public record HoldResponse(String holdId, String expiresAt) {}
}

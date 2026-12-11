# HoldMySeat

## Architecture

<!-- mermaid-checked: no \n, no em-dash/en-dash, no {} in labels, subgraphs are id["label"], arrows are -->|"label"|, all subgraphs closed by end, ids unique -->
```mermaid
flowchart LR
    UI["UI"] --> Controller["Controller"]
    Controller --> Service["Service"]
    Service --> Repository["Repository"]
    Repository --> Database[("Database")]
```

- UI shows seats and submits requests.
- Controller accepts API calls and responds.
- Service applies booking and hold rules.
- Repository reads and writes seat records.
- Database stores seats, holds, and bookings.

## Application screenshot

![HoldMySeat seat booking page](docs/images/holdmyseat-ui.png)

SeatHold is a single-theatre seat booking demo built with Java 23, Spring Boot, Maven, H2, and plain HTML, CSS, and JavaScript.

## Run the application

1. Install Java 23 and Maven.
2. Make the supplied `seats.json` available at the path configured by `holdmyseat.seats` in `src/main/resources/application.properties` (by default, `src/main/java/com/holdmyseat/repository/seats.json`).
3. From the repository root, run:

   ```powershell
   mvn spring-boot:run
   ```

4. Open <http://localhost:8080>.

The application uses a file-based H2 database at `./holdmyseat-db`. The browser creates a UUID user ID in local storage and sends it as `X-User-Id`.

## Run the tests

```powershell
mvn test
```

The suite includes inventory normalization and no-lonely-seat tests, all-or-nothing hold coverage, and a real H2 concurrency test that sends 20 simultaneous requests for one seat.

## APIs

| Method | Path | Purpose |
| --- | --- | --- |
| `GET` | `/seats` | List seats and their states. |
| `POST` | `/holds` | Hold 1-4 seat UUIDs for two minutes. |
| `POST` | `/holds/{holdId}/confirm` | Confirm a hold. |
| `DELETE` | `/holds/{holdId}` | Cancel a hold. |

Use the UUID in the `id` field returned by `GET /seats` as a `seatIds` value. `sourceId` is the original inventory pseudo-ID; it can be malformed or duplicated and is not the API identity.

## Rule 1: simultaneous holds

Hold creation runs in a transaction. The service loads each requested seat using a JPA pessimistic write lock (`SeatRepository.findAllLocked`). Requests for the same seat serialize: after the first request commits its hold, the next request sees the active hold and receives `409`, rather than also seeing the seat as free.

To run the concurrent request demonstration while the app is running:

```powershell
python scripts\check_concurrent_holds.py
```

The script sends 50 simultaneous requests by default, prints the `201` and `409` counts, and cancels the successful hold afterward.

## Booking decisions and limitations

- A user may create another independent hold while an earlier hold is active. Each request has its own hold ID and expiry.
- A request is rejected if the resulting seat state creates a new lonely seat. The backend evaluates the complete requested set; the UI also warns before submission.
- Bookings and active hold expiries are stored in H2. Expired holds are treated as free and cleaned up at startup or during API calls; there is no background cleanup worker.
- The seat-row lock serializes requests competing for the same requested seat. It does not globally serialize no-lonely checks for concurrent requests on different seats.
- Inventory normalization details and known source-data issues are documented in [DATA_ISSUES.md](./DATA_ISSUES.md).

# Decisions and clarifications

## Inventory identity and recovery

- Keep each source ID exactly as written, even when it is malformed or duplicated, as a `sourceId` pseudo-ID. Use a separate UUID for the database/API seat identity.
- Use row and positive seat number to recover a seat's position when its source ID does not match that position. Skip records with a null or empty source ID because they cannot be reliably identified.
- Keep the available B2 record and move the conflicting row-B `C2` sold record to B8, the only missing position in that row. This reuses the supplied record; it does not invent a seat.
- Treat `seatCount` as descriptive rather than a hard ceiling for valid numbered records. Import D9 even though row D declares eight seats; skip D6 because its ID is null.
- For duplicate physical positions, the later source record wins.

## Seat labels in the UI

The frontend sorts each row's imported seats by their backend position and displays consecutive column labels starting at 1. These labels are presentation-only and do not change source IDs, database IDs, API numbers, or booking behavior. For row D, positions D1-D5 and D7-D9 appear as columns 1-8; no D6 record is created.

## Booking policies retained from the original prompt

- A new hold replaces that user's previous active hold and starts a fresh two-minute expiry.
- Reject a hold that creates a newly lonely available seat; evaluate the complete requested set together.
- Persist active hold expiry timestamps and booked seats across restarts, and release expired holds when detected.

The inventory and display decisions above clarify malformed source data and seat labels; they do not override these booking policies. These are the prompt's intended policies, not a claim that each has been verified as implemented: the current service does not yet replace a user's previous hold, schedule expiry cleanup independently of requests, or globally serialize no-lonely checks for different seat sets.

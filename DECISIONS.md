# Decisions

## Section 7: choices

### 1. Holding again

Allow a user to place another hold while an earlier hold is active.
Each request creates an independent hold ID and expiry; it does not cancel the user's earlier seats.
This keeps retries simple and avoids releasing seats the user already reserved.

### 2. Impossible request

Reject the complete request if applying it would create a new lonely available seat.
Evaluate all requested seats together so a valid group is not rejected based on a partial update.
Existing lonely seats do not invalidate an unrelated request.

### 3. Server restart

Persist active holds, their expiry timestamps, and booked seat states in the file-based H2 database.
After restart, an unexpired hold remains active; an expired hold is treated as free and cleared at startup or on an API call.
Expiry is based on server time, so a restart does not extend the two-minute hold.

## Inventory and display clarifications

- Preserve each source pseudo-ID exactly as written and use a separate UUID as the database/API identity.
- Recover positions from row and positive seat number; keep the available B2 and move the conflicting sold row-B `C2` record to B8.
- Import valid positions beyond a stale `seatCount`, including D9; skip D6 because it has no source ID.
- Sort seats by backend position in the UI and show consecutive row-local column numbers. Row D's positions D1-D5 and D7-D9 are labelled 1-8 without creating D6.

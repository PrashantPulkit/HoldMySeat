# Seat inventory data handling

The importer reads [`seats.json`](src/main/java/com/holdmyseat/repository/seats.json) without changing it. It derives canonical seat IDs from the row and seat number, accepts only rows A-D and positions 1-8, and logs repairs and exclusions. It never creates a seat for a missing position.

## Record issues

| Source data | Handling |
| --- | --- |
| Row A contains both `A3` and lowercase `a3` with the same status and price. | Normalize the ID to `A3` and keep one record. |
| Row B has `B2` available and another record at row B/seat 2 with ID `C2` and status `sold`. | Normalize the mismatched ID using its row and seat coordinates, then exclude B2 because the two records conflict on status. The separate valid C2 record in row C remains. |
| Row B declares 8 seats but has no B8 record; B2 is also ambiguous. | Import only the six unambiguous records. B2 and B8 remain gaps; neither is invented. |
| Row C contains two C4 records with different prices (the row base price and a 350 override). | Exclude C4 because its duplicate records conflict. |
| Row C5 has a HOLD expiry of `2025-11-30T20:05:00+05:30`. | Treat it as available once that source hold has expired. |
| Row D uses ID `D-1` for seat 1, has whitespace around `D3`, and a null ID for seat 6. | Normalize these IDs to D1, D3, and D6 from their valid row/seat coordinates. |
| Row D contains seat number 9 (D9), outside the supported 1-8 range. | Exclude D9. |
| Row E contains E1 and E2, outside the supported A-D rows. | Exclude the row and its records. |
| Existing database rows are no longer in the validated inventory. | Remove those stale seat rows during import, while preserving bookings for valid seats that remain in the inventory. |

## Price and status normalization

| Source value | Handling |
| --- | --- |
| A2 price `₹550` | Parse as ₹550. |
| A5 price `-500` | Reject the negative override and use row A's ₹500 base price. |
| Row B base price `"400"` | Parse the numeric string as ₹400; B4's seat number `"4"` is also parsed as a number. |
| Row D `basePricePaise: 20000` | Convert from paise to ₹200.00. |
| Lowercase status `sold` | Normalize case and treat as BOOKED. |
| B6 status `BROKEN` | Keep the real seat position but mark it unavailable. |
| Unknown statuses or malformed hold expiries | Keep the position unavailable rather than making it bookable. |

The importer compares duplicate prices numerically, so equivalent decimal representations do not create a false conflict. Conflicting duplicates are excluded rather than choosing an arbitrary record. The API and frontend use the normalized per-seat price; the frontend sums those values for the displayed total.

# Seat inventory data handling

The importer reads [`seats.json`](src/main/java/com/holdmyseat/repository/seats.json) without modifying it. Each written ID is retained as a source/pseudo ID, while the database and API use a separate UUID seat ID. Source IDs may be malformed or duplicated.

The row and positive seat number determine the imported position. Numeric values and numeric strings are parsed through their text representation. A stale `seatCount` does not cap an otherwise valid position, so D9 is imported despite row D declaring eight seats. A malformed source ID does not invalidate a record when its coordinates are recoverable; a null or empty ID is skipped.

The frontend sorts imported seats in each row by their imported position and labels them consecutively from 1. This is a display-only ordinal: row D's imported positions D1-D5 and D7-D9 are shown as columns 1-8. D6 is not created, and the API/database positions remain unchanged.

## Record issues

| Source data | Handling |
| --- | --- |
| Row A contains `A3` followed by lowercase `a3` at the same position. | The later record replaces the earlier record. Its written pseudo-ID `a3` is retained. |
| Row B has an AVAILABLE `B2`, then a SOLD record with source ID `C2` and seat number 2. | Keep B2 AVAILABLE. Since the row declares 8 seats and B8 is its only missing position, move the existing mismatched record to B8. Keep its source pseudo-ID `C2` and SOLD/BOOKED state. |
| Row C also contains a `C2`. | Keep it as a different database seat from row-B B8. Both can retain source pseudo-ID `C2`; their UUID database IDs distinguish them. |
| B4 stores the seat number as string `"4"` and the row base price as string `"400"`. | Parse both strings as numeric values. |
| B6 has status `BROKEN`. | Keep the valid B6 position and mark it unavailable, following the explicit source status. |
| Row C has two C4 records; the later record has price 350. | Use the later record, replacing the earlier record at that same position. C4 remains available at ₹350. |
| Row C5 has a HOLD expiry of `2025-11-30T20:05:00+05:30`. | Treat it as available because the source hold has expired. |
| Row D uses ID `D-1` for seat 1 and has whitespace around ID ` D3 `. | Keep these exact written IDs as pseudo-IDs while placing the records at D1 and D3 using row/seat coordinates. |
| Row D seat 6 has a null ID. | Skip the record because it has no usable source identifier. The UI compacts the remaining visible seats; this does not create D6. |
| Row D declares 8 seats but contains valid records at positions 7, 8, and 9. | Import all three because their positions and IDs are valid. Log the count/position mismatch. The API keeps positions D7-D9; the UI labels these seats 6-8 so the eight imported seats align in an eight-column grid. |
| Row E contains E1 and E2, outside supported rows A-D. | Skip the row and its records. |
| Existing database rows are no longer in the imported inventory. | Remove stale rows. Reuse an existing row at the same physical position when possible, preserving its database ID and any booking. |

## Price and status normalization

| Source value | Handling |
| --- | --- |
| A2 price `₹550` | Remove nonnumeric symbols and parse as ₹550. |
| A5 price `-500` | Preserve the negative sign during parsing, reject the negative override, and use row A's ₹500 base price. |
| Row B base price `"400"` | Parse as ₹400. |
| Row D `basePricePaise: 20000` | Convert from paise to ₹200.00. |
| Lowercase status `sold` | Normalize case and treat as BOOKED. |
| Unknown statuses or malformed hold expiries | Keep the valid position unavailable rather than making it bookable. |

For duplicate physical coordinates, the later record wins. The source JSON remains the authoritative, unchanged input; all normalization happens during import.

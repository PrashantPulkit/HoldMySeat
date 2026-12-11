# AI usage

- Copilot was used to help implement first drafts, starter code and review the Java importer and and draft tests and documentation.

## What It Did Wrong

- An early interpretation treated conflicting or malformed seat records as seats to exclude and treated `seatCount: 8` as a hard cap, which would have dropped B2 or D9. The developer corrected that interpretation: retain recoverable records, preserve source pseudo-IDs separately from UUID database IDs, keep B2 available, recover the sold row-B record as B8, and import D9.
  
- The developer reviewed the source JSON and UI behavior, clarified which records should remain available or booked, and specified that the UI should number the eight imported D-row seats consecutively as columns 1-8. These decisions were used to revise the importer, frontend, tests, and documentation.

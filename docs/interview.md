# Interview walkthrough

## Why can a Java availability check still allow a double booking?

In this implementation the schedule reads `BookingService.blocks()` to draw the free and occupied intervals. That query runs against a snapshot. Under PostgreSQL's Read Committed isolation, two requests could both query SOL-01 before either inserts and each see a free slot. Even wrapping a preflight read and an insert in a default transaction leaves the gap between those operations.

`BookingService.create()` leaves the final decision to PostgreSQL. The partial exclusion constraint in [V1__lab_schema.sql](../src/main/resources/db/migration/V1__lab_schema.sql) disallows two active rows with equal equipment IDs and intersecting `tstzrange(..., '[)')` values. A competing insert waits for an in-flight conflicting transaction. After a winner commits, the loser gets `23P01`. The service maps that named constraint to a slot conflict after rollback. If PostgreSQL detects an exclusion-check deadlock first, the service retries the full transaction for `40P01`. The constraint also arbitrates booking versus maintenance and excludes cancelled rows from the active comparison. [PostgreSQL range constraints](https://www.postgresql.org/docs/17/rangetypes.html#RANGETYPES-CONSTRAINT), [Read Committed isolation](https://www.postgresql.org/docs/17/transaction-iso.html#XACT-READ-COMMITTED).

```mermaid
sequenceDiagram
    participant A as Terminal A · SOL-01 09:00–10:00
    participant B as Terminal B · SOL-01 09:30–10:30
    participant DB as PostgreSQL
    par Competing transactions
        A->>DB: Claim borrower 1 / key A and attempt INSERT
        B->>DB: Claim borrower 2 / key B and attempt INSERT
    end
    Note over A,DB: Lane B won in the recorded run
    DB-->>B: Insert permitted
    B->>DB: Write CREATED event and commit
    DB-->>A: 23P01 overlap
    A->>DB: Roll back key claim
    Note over A,B: A receives 409 and B receives 201
```

With the same key, the unique index on `(borrower_id, request_key)` arbitrates first. `ON CONFLICT DO NOTHING` can wait for a concurrent claim. A new Read Committed statement sees the winner's receipt after commit. The deferred foreign key ties the claim to a booking by commit time. A rolled-back claim leaves the key reusable. The audit insert commits with the booking.

## Make it yours

1. **Choose hours.** Opening hours live in `opening_hours`. On an already migrated database, add `V3__personal_lab_hours.sql` under `src/main/resources/db/migration/` using SQL such as `UPDATE opening_hours SET opens = TIME '08:45', closes = TIME '16:30' WHERE weekday = 1;`. Weekdays follow ISO numbering. Restart and inspect Monday's schedule and the availability endpoint. Try 08:45–09:00 and 16:30–16:45. Expect `201` and `400` with the fixture clock and an available station. If you move the 09:00 fixture outside your chosen hours, update the demo race times and test fixtures together.
2. **Write an equipment rule.** In [BookingRules.java](../src/main/java/edu/campus/lab/booking/BookingRules.java), change `limitMinutes()` for OSC-02 from 60 to 45. Run `.\mvnw.cmd -Dtest=BookingRulesTest test` after updating its cap boundary test. Verify that `GET /api/equipment/4/availability?date=2030-04-08` returns `maxMinutes: 45` and that 09:00–09:45 succeeds while 09:00–10:00 returns `400`. Update the integration expectations and the OpenAPI cap values, then rerun `verify`.
3. **Show a collision from two terminals.** With the fixture clock and SOL-01 clear, run the following commands in two PowerShell windows on Windows. The named events release the requests when both terminals are ready.

   **Terminal A**

   ```powershell
   .\scripts\demo.ps1 -RunId interview-01 -Lane A
   ```

   **Terminal B**

   ```powershell
   .\scripts\demo.ps1 -RunId interview-01 -Lane B
   ```

   Copy the winner's `location` and `borrowerId`. Cancel it with `Invoke-RestMethod "http://127.0.0.1:8080$location" -Method Delete -Headers @{ 'X-Borrower-Id' = "$borrowerId" }` after setting those variables. Use a new `RunId` on each race. The application keeps the previous receipt as history. [Recorded results](evidence.md#two-powershell-processes).

## Demonstrations and resume bullets

### Software Developer Intern

Show the two PowerShell requests, the `201`/`409` pair, and the repeated winner receipt in the scripted demo.

- Built a server-rendered lab reservation workflow with a daily availability timeline, confirmation references, and cancellation.
- Demonstrated concurrent booking and idempotent retry using two HTTP clients, with one winning reference and a replay of the original receipt.

### Java Developer Intern

Point to the immutable Java records, the injected `Clock`, the PostgreSQL migration, the `23P01` mapping, and `BookingIT`.

- Implemented a Java 21 and Spring Boot booking service with timezone-aware validation and half-open reservation intervals.
- Verified competing bookings, adjacent slots, maintenance blocks, and rollback-and-retry behavior with JUnit tests running against PostgreSQL 17.10.

### Backend Developer Intern

Walk through the status mapping, the losing transaction, the persisted rows, and the scoped key constraint.

- Enforced active-slot exclusivity in PostgreSQL with a partial GiST exclusion constraint shared by reservations and maintenance.
- Committed idempotency and audit records atomically with reservations, and verified one active slot and one creation event after competing requests.

# Verification evidence

The checks ran locally on Windows with Java 21 and PostgreSQL 17.10. The demo used seeded people, equipment, opening hours, and maintenance. The HTTP responses and database rows below came from the running application.

| Input | Command | Expected | Observed | Output |
| --- | --- | --- | --- | --- |
| Empty PostgreSQL database and Java sources | `.\mvnw.cmd -B -ntp spotless:apply clean verify` with `LAB_TEST_JDBC` set | Formatting, build, schema migration, and tests pass | Flyway applied versions 1 and 2 to a fresh schema. Six unit tests and ten integration tests passed. | [Maven output excerpt](evidence/verify.txt) |
| Two HTTP clients, different keys, overlapping SOL-01 slots | `BookingIT#differentKeysAndOverlappingRequestsLeaveExactlyOneActiveRowAndEvent` through `verify` | One 201, one 409, one committed slot, key and creation event | Assertions passed against PostgreSQL | [Maven output](evidence/verify.txt) |
| Two clients, same borrower, same key and slot | `BookingIT#concurrentSameKeyCreatesOneReceiptAndOneEvent` and `.\scripts\demo.ps1` | One 201 and one 200 with identical receipts and one creation event | Both HTTP receipts contained `15c327e3-3eac-4a24-9d5a-6496d81f2d83`. SQL shows a single creation event for that reference. | [HTTP capture](evidence/demo-http.json), [database rows](evidence/database-rows.json) |
| Cancel winner, resubmit the losing key | `.\scripts\demo.ps1 -RunId lab-verified` and `BookingIT#rollbackLetsLosingClientResubmitSameKeyAfterRelease` | Cancellation releases slot while keeping history. Conflicting request can retry with the same key. | Winner history showed `CREATED` then `CANCELLED`. The losing request subsequently returned 201. | [HTTP capture](evidence/demo-http.json), [database rows](evidence/database-rows.json) |
| Adjacent slots, equivalent offsets, cross-midnight input, maintenance, bad input | `.\mvnw.cmd -B verify` | Adjacency succeeds, equivalent UTC inputs replay, invalid input returns 400, unknown equipment returns 404, maintenance conflict returns 409 | Unit and real PostgreSQL assertions passed | [Test source](../src/test/java/edu/campus/lab/booking/BookingIT.java), [Maven output](evidence/verify.txt) |
| OpenAPI file | `npx @redocly/cli lint docs/openapi.yaml --extends minimal` | Valid OpenAPI document | Validated successfully | [OpenAPI](openapi.yaml), [lint output](evidence/openapi.txt) |
| Real browser workflow | Playwright against the running app on port 18080 | Empty/closed states, usable keyboard flow, pending submission, readable conflict, confirmation, cancellation, database error, and mobile layout | Browser assertions and real database outage check passed | [Browser checks](evidence/browser.txt), [desktop](screenshots/schedule.png), [mobile](screenshots/mobile.png), [conflict](screenshots/conflict.png), [confirmation](screenshots/confirmation.png) |

Docker was unavailable on this host. Maven used the native PostgreSQL path to exercise the full test suite. With Docker running and `LAB_TEST_JDBC` unset, run `.\mvnw.cmd -B verify` to exercise the Testcontainers startup path. The GitHub Actions workflow runs that path on Ubuntu.

## Two PowerShell processes

Both processes used `-RunId lab-two-terminals` and the running application on port 18080. Lane A requested 09:00–10:00 for borrower 1. Lane B requested 09:30–10:30 for borrower 2. Both targeted SOL-01 on 2030-04-08 in Asia/Kolkata.

| Lane | Command | Observed |
| --- | --- | --- |
| A | `.\scripts\demo.ps1 -BaseUrl http://127.0.0.1:18080 -RunId lab-two-terminals -Lane A` | [409 slot-conflict](evidence/terminal-a.txt) |
| B | `.\scripts\demo.ps1 -BaseUrl http://127.0.0.1:18080 -RunId lab-two-terminals -Lane B` | [201 Created](evidence/terminal-b.txt) with reference `2c292c23-95f5-4b2c-88bb-edf1df4a4c09` |

Before cancellation, the database had one row joined to these two request keys. The winning key was `lab-two-terminals-b`, with UTC boundaries 04:00–05:00, `cancelled_at = NULL`, and exactly one `CREATED` event. The losing key had no committed row. PostgreSQL reported the active exclusion constraint in the same [capture](evidence/database-rows.json).

Query equivalent evidence against a local database using `psql`. Use your host, port, and role.

```powershell
psql -h 127.0.0.1 -p 5432 -U lab -d lab -v run_id=lab-two-terminals -f '.\docs\evidence\inspect-race.sql'
```

The [full demo capture](evidence/demo-http.json) also shows the winner's same-key retry returning 200, a changed request returning 409, cancellation, and a successful retry by the original loser. Rows from the full demo show cancellation because the script releases its own reservations after verification.

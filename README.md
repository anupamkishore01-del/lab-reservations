# Campus Lab Reservations

Reserve a soldering station or oscilloscope from a daily schedule or a terminal. Two students may see the same free time. When they both submit, PostgreSQL commits one reservation and the API explains the collision to the other student.

![Daily schedule running against local PostgreSQL](docs/screenshots/schedule.png)

## Run locally

Use Java 21 and Docker Compose. Open PowerShell in the extracted `lab-reservations` folder and run these commands.

```powershell
$env:LAB_DB_PASSWORD = [System.Net.NetworkCredential]::new('', (Read-Host 'Local database password' -AsSecureString)).Password
$env:LAB_FIXED_NOW = '2030-04-08T03:00:00Z'
docker compose up -d --wait
.\mvnw.cmd spring-boot:run
```

Open [the schedule](http://127.0.0.1:8080/). Select Mira Rao, reserve SOL-01 from 09:00 to 10:00, copy the confirmation reference, then cancel the reservation under **My reservations**. SOL-02 is out of service 11:00–13:00 for tip replacement. The app uses the system clock when `LAB_FIXED_NOW` is unset. With the fixture clock enabled, **Today** means Monday, April 8, 2030.

Run the HTTP demo in a second PowerShell terminal at the project root.

```powershell
.\scripts\demo.ps1
```

The demo races two requests, replays the winner, races a same-key pair, shows ordered history, and retries the losing request after release. It cancels the bookings it creates and saves the actual HTTP responses to `demo-results/demo.json`. The fixture's SOL-01 and OSC-01 slots around 09:00 must be free before running it. If PowerShell blocks local scripts, use `powershell.exe -NoProfile -ExecutionPolicy Bypass -File '.\scripts\demo.ps1'` for that invocation.

### Native PostgreSQL

Use PostgreSQL 17 with the `btree_gist` extension files installed. Create a dedicated database and role from `psql` as a local administrator.

```sql
CREATE ROLE lab LOGIN;
\password lab
CREATE DATABASE lab OWNER lab;
```

Set `LAB_DB_PASSWORD` and `LAB_FIXED_NOW` as above. Start with `.\mvnw.cmd spring-boot:run`. The default URL is `jdbc:postgresql://127.0.0.1:5432/lab`. Override `LAB_DB_URL` and `LAB_DB_USER` if needed. [Example configuration](config/example.env) lists environment variables. Flyway creates the schema and fixtures at startup. If using a restricted migration role, have a database administrator install `btree_gist` into `public` before startup. Stop the app with Ctrl+C and stop the Compose database with `docker compose stop`.

### Tests

```powershell
.\mvnw.cmd -B verify
```

This runs JUnit, Testcontainers with PostgreSQL 17.10, and the Spotless check. CI runs the same Maven lifecycle using Java 21 and Docker. With a dedicated native test database, the integration suite runs against a fresh generated schema.

```powershell
$env:LAB_TEST_JDBC = 'jdbc:postgresql://127.0.0.1:5432/lab_test'
$env:LAB_TEST_USER = 'lab'
$env:LAB_TEST_PASSWORD = $env:LAB_DB_PASSWORD
.\mvnw.cmd -B verify
```

Create `lab_test` first with the test role as owner. The generated test schema is retained for inspection on the native path. Use `.\mvnw.cmd spotless:apply` to format Java files.

## How it works

```mermaid
flowchart LR
    Student["Server-rendered schedule"] --> Service["BookingService"]
    Terminal["HTTP JSON API"] --> Service
    Service --> Rules["Kolkata calendar and booking rules"]
    Service --> DB["PostgreSQL transaction"]
    DB --> Slots["Bookings and maintenance · exclusion constraint"]
    DB --> Keys["Borrower-scoped idempotency records"]
    DB --> Events["Ordered creation and cancellation events"]
```

- Treat slots as half-open intervals `[start,end)` on a 15-minute grid. The end of one booking can equal the start of the next. Bookings stay within one Asia/Kolkata lab day, begin at or after the current time, and last up to two hours. OSC-02 has a one-hour cap.
- Pass explicit offsets to the API. Java normalizes them to `Instant` and PostgreSQL stores them in `timestamptz`. The schedule converts them back to lab time.
- Availability is a snapshot. A partial GiST exclusion constraint rejects intersecting active ranges for the same equipment, including maintenance. PostgreSQL reports `23P01` for that constraint, and the app returns `409 slot-conflict`.
- A create transaction claims the borrower/key pair, inserts the slot, and writes its audit event. A failure rolls back the claim. A same-key winner's immutable receipt stays replayable after cancellation. Cancellation marks the slot and records one event in its own transaction.

See the [API examples](docs/api.md), [OpenAPI specification](docs/openapi.yaml), and [recorded evidence](docs/evidence.md). The [interview walkthrough](docs/interview.md) includes the race sequence, resume bullets, and the opening-hours and equipment-rule customization.

## Local identity boundary

The UI borrower selector and `X-Borrower-Id` are trusted local input. The app binds to loopback and ships fictional people. Anyone with access to the local app can select a demo borrower. A shared deployment would require authentication, authorization, and browser request protection. Maintenance is seeded or managed by a database operator. The schedule updates on navigation and form submission.

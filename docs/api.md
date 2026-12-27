# Terminal API

Run the application with the fixture clock. Use PowerShell from the project root to reserve an open SOL-01 slot with borrower 1.

```powershell
$base = 'http://127.0.0.1:8080'
$body = @{
  equipmentId = 1
  startsAt = '2030-04-08T09:00:00+05:30'
  endsAt = '2030-04-08T10:00:00+05:30'
} | ConvertTo-Json -Compress
$headers = @{ 'X-Borrower-Id' = '1'; 'Idempotency-Key' = "bench-$([guid]::NewGuid())" }

Invoke-RestMethod "$base/api/equipment"
Invoke-RestMethod "$base/api/equipment/1/availability?date=2030-04-08"
$receipt = Invoke-RestMethod "$base/api/bookings" -Method Post -Headers $headers -ContentType 'application/json' -Body $body
$path = "$base/api/bookings/$($receipt.reference)"
Invoke-RestMethod $path -Headers $headers
Invoke-RestMethod "$base/api/bookings" -Method Post -Headers $headers -ContentType 'application/json' -Body $body
Invoke-RestMethod $path -Method Delete -Headers $headers
Invoke-RestMethod "$path/history" -Headers $headers
```

### Observed create response

The captured run recorded `201 Created` for borrower 2, with `Location: /api/bookings/bb7b5f58-7e0f-4cdf-9a8b-b62318d58f8a`. [Captured responses](evidence/demo-http.json).

```json
{
  "reference": "bb7b5f58-7e0f-4cdf-9a8b-b62318d58f8a",
  "borrowerId": 2,
  "equipmentId": 1,
  "startsAt": "2030-04-08T04:00:00Z",
  "endsAt": "2030-04-08T05:00:00Z",
  "createdAt": "2030-04-08T03:00:00Z"
}
```

The retry returned `200 OK`, `Idempotency-Replayed: true`, and the same receipt. Fetch the booking itself for its current status. Fetch history for the `CREATED` and `CANCELLED` events ordered by sequence.

### Observed overlap response

```json
{
  "type": "urn:campus-lab:problem:slot-conflict",
  "title": "Conflict",
  "status": 409,
  "detail": "That equipment is already booked or out of service during part of the requested time. Choose another slot.",
  "instance": "/api/bookings",
  "code": "slot-conflict"
}
```

| Status | Meaning |
| --- | --- |
| 200 | Read, replay, or cancellation succeeded |
| 201 | New reservation created |
| 400 | Missing or invalid input, past slot, or booking rule violation |
| 404 | Missing equipment, borrower, or booking within that borrower's scope |
| 409 | `slot-conflict` for an overlapping booking or maintenance block, or `idempotency-conflict` for a changed request with a committed key |
| 500 | Database operation failed unexpectedly |

Dates in availability use the lab calendar. Availability reports `openingHours: null` on closed days and lists active blocked intervals. [OpenAPI](openapi.yaml) describes response shapes and parameters.

[CmdletBinding()]
param(
    [string]$BaseUrl = 'http://127.0.0.1:8080',
    [string]$OutputFile = (Join-Path $PSScriptRoot '../demo-results/demo.json'),
    [ValidatePattern('^[A-Za-z0-9-]{1,48}$')]
    [string]$RunId = ('lab-' + [Guid]::NewGuid().ToString('N').Substring(0, 12)),
    [ValidateSet('A', 'B')]
    [string]$Lane
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http
$uriBase = $BaseUrl.TrimEnd('/')
$clients = @([Net.Http.HttpClient]::new(), [Net.Http.HttpClient]::new())
$responses = [System.Collections.Generic.List[object]]::new()
$cleanup = [System.Collections.Generic.List[object]]::new()

function New-Request {
    param([string]$Method, [string]$Path, [int]$Borrower, [string]$Key, [string]$Body)
    $request = [Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::new($Method), "$uriBase$Path")
    $request.Headers.Add('X-Borrower-Id', "$Borrower")
    if ($Key) { $request.Headers.Add('Idempotency-Key', $Key) }
    if ($Body) { $request.Content = [Net.Http.StringContent]::new($Body, [Text.Encoding]::UTF8, 'application/json') }
    return $request
}

function Read-Reply {
    param([string]$Label, $Task)
    $response = $Task.GetAwaiter().GetResult()
    try {
        $body = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult() | ConvertFrom-Json
        $result = [pscustomobject]@{
            label = $Label
            status = [int]$response.StatusCode
            contentType = [string]$response.Content.Headers.ContentType
            location = [string]$response.Headers.Location
            idempotencyReplayed = $response.Headers.Contains('Idempotency-Replayed')
            body = $body
        }
        $responses.Add($result)
        Write-Host ("{0,-24} HTTP {1}  {2}" -f $Label, $result.status, $body.reference)
        return $result
    } finally {
        $response.Dispose()
    }
}

function New-BookingRequest {
    param([int]$Borrower, [string]$Key, [int]$Equipment, [string]$Start, [string]$End)
    $body = @{ equipmentId = $Equipment; startsAt = "2030-04-08T${Start}:00+05:30"; endsAt = "2030-04-08T${End}:00+05:30" } | ConvertTo-Json -Compress
    return New-Request 'POST' '/api/bookings' $Borrower $Key $body
}

function Invoke-DemoRequest {
    param([string]$Label, [Net.Http.HttpRequestMessage]$Request)
    try {
        return Read-Reply $Label ($clients[0].SendAsync($Request))
    } finally {
        $Request.Dispose()
    }
}

function Invoke-DemoPair {
    param([string]$Label, [Net.Http.HttpRequestMessage]$First, [Net.Http.HttpRequestMessage]$Second)
    try {
        $firstTask = $clients[0].SendAsync($First)
        $secondTask = $clients[1].SendAsync($Second)
        Read-Reply "$Label A" $firstTask
        Read-Reply "$Label B" $secondTask
    } finally {
        $First.Dispose()
        $Second.Dispose()
    }
}

function Assert-Status {
    param($Reply, [int]$Expected)
    if ($Reply.status -ne $Expected) { throw "Expected HTTP $Expected for $($Reply.label), received $($Reply.status)." }
}

try {
    if ($Lane) {
        $otherLane = if ($Lane -eq 'A') { 'B' } else { 'A' }
        $mine = [Threading.EventWaitHandle]::new($false, [Threading.EventResetMode]::ManualReset, "CampusLab-$RunId-$Lane")
        $theirs = [Threading.EventWaitHandle]::new($false, [Threading.EventResetMode]::ManualReset, "CampusLab-$RunId-$otherLane")
        try {
            Write-Host "Lane $Lane ready. Start lane $otherLane with the same RunId within 90 seconds."
            [void]$mine.Set()
            if (-not $theirs.WaitOne(90000)) { throw "Lane $otherLane did not reach the barrier." }
            $request = if ($Lane -eq 'A') { New-BookingRequest 1 "$RunId-a" 1 '09:00' '10:00' }
                       else { New-BookingRequest 2 "$RunId-b" 1 '09:30' '10:30' }
            Invoke-DemoRequest "Terminal $Lane" $request | ConvertTo-Json -Depth 15
        } finally {
            $mine.Dispose()
            $theirs.Dispose()
        }
        return
    }

    $availability = Invoke-DemoRequest 'Availability before' (New-Request 'GET' '/api/equipment/1/availability?date=2030-04-08' 1)
    Assert-Status $availability 200
    $pair = @(Invoke-DemoPair 'Overlap' (New-BookingRequest 1 "$RunId-a" 1 '09:00' '10:00') (New-BookingRequest 2 "$RunId-b" 1 '09:30' '10:30'))
    foreach ($reply in $pair | Where-Object status -eq 201) { $cleanup.Add($reply) }
    $won = @($pair | Where-Object status -eq 201)
    $lost = @($pair | Where-Object { $_.status -eq 409 -and $_.body.code -eq 'slot-conflict' })
    if ($won.Count -ne 1 -or $lost.Count -ne 1) { throw 'Expected one creation and one slot conflict. Check the fixture day for earlier reservations.' }
    $winner = $won[0]
    $borrower = $winner.body.borrowerId
    $winnerRequest = if ($borrower -eq 1) { New-BookingRequest 1 "$RunId-a" 1 '09:00' '10:00' }
                     else { New-BookingRequest 2 "$RunId-b" 1 '09:30' '10:30' }
    $replay = Invoke-DemoRequest 'Winner retry' $winnerRequest
    Assert-Status $replay 200
    if (-not $replay.idempotencyReplayed -or $replay.body.reference -ne $winner.body.reference) { throw 'The retry changed the original receipt.' }
    Assert-Status (Invoke-DemoRequest 'Changed key payload' (New-BookingRequest $borrower $(if ($borrower -eq 1) {"$RunId-a"} else {"$RunId-b"}) 1 '10:30' '11:00')) 409
    Assert-Status (Invoke-DemoRequest 'Availability after' (New-Request 'GET' '/api/equipment/1/availability?date=2030-04-08' 1)) 200

    $same = @(Invoke-DemoPair 'Same key' (New-BookingRequest 1 "$RunId-same" 3 '09:00' '10:00') (New-BookingRequest 1 "$RunId-same" 3 '09:00' '10:00'))
    foreach ($reply in $same | Where-Object status -eq 201) { $cleanup.Add($reply) }
    if ((($same.status | Sort-Object) -join ',') -ne '200,201' -or $same[0].body.reference -ne $same[1].body.reference) {
        throw 'Expected one original receipt and one identical replay.'
    }

    Assert-Status (Invoke-DemoRequest 'Winner cancellation' (New-Request 'DELETE' $winner.location $borrower)) 200
    $history = Invoke-DemoRequest 'Winner history' (New-Request 'GET' ($winner.location + '/history') $borrower)
    Assert-Status $history 200
    if (($history.body.events.type -join ',') -ne 'CREATED,CANCELLED') { throw 'Unexpected audit history.' }

    $loserRequest = if ($borrower -eq 1) { New-BookingRequest 2 "$RunId-b" 1 '09:30' '10:30' }
                    else { New-BookingRequest 1 "$RunId-a" 1 '09:00' '10:00' }
    $retried = Invoke-DemoRequest 'Loser retries after release' $loserRequest
    Assert-Status $retried 201
    $cleanup.Add($retried)
} finally {
    try {
        if (-not $Lane) {
            foreach ($reply in $cleanup) {
                Assert-Status (Invoke-DemoRequest 'Cleanup cancellation' (New-Request 'DELETE' $reply.location $reply.body.borrowerId)) 200
            }
            $outputPath = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputFile)
            [void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($outputPath))
            $log = [ordered]@{ runId = $RunId; date = '2030-04-08'; baseUrl = $BaseUrl; responses = $responses.ToArray() }
            [IO.File]::WriteAllText($outputPath, ($log | ConvertTo-Json -Depth 15) + [Environment]::NewLine)
            Write-Host "HTTP evidence: $outputPath"
        }
    } finally {
        foreach ($client in $clients) { $client.Dispose() }
    }
}

param([Parameter(Mandatory=$true)][string]$ProcessCsv)
$ErrorActionPreference = 'Stop'
$raw = Split-Path -Parent $ProcessCsv
$rows = @(Get-Content $ProcessCsv | Where-Object { $_ -notlike '#*' } | ConvertFrom-Csv)
$expected = @('firstPage','eventId','bundleId','traceId','transactionId','correlationId','entityType','entityId','eventType','serviceName','timeRange','combined','pagination','bundleReplay')
if ($rows.Count -ne 14 -or (@($rows.query) -join '|') -ne ($expected -join '|')) { exit 2 }
foreach ($row in $rows) {
    if ($row.status -eq 'NOT_APPLICABLE') { if ($row.p50_ns -or $row.samples -or $row.warmups -or $row.checksum) { exit 3 }; continue }
    if ($row.status -ne 'OK' -or [int]$row.samples -ne 1000 -or [int]$row.warmups -ne 10 -or [string]::IsNullOrWhiteSpace($row.checksum)) { exit 4 }
    foreach ($field in 'p50_ns','p95_ns','p99_ns','mean_ns','min_ns','max_ns','alloc_bytes_per_query','gc_collections_delta','gc_millis_delta') { if ($row.$field -notmatch '^-?\d+$') { exit 5 } }
    $latencyPath = Join-Path $raw (([IO.Path]::GetFileNameWithoutExtension($ProcessCsv)) + '-' + $row.query + '-latency-ns.csv')
    if (!(Test-Path $latencyPath)) { exit 6 }
    $latency = @(Import-Csv $latencyPath)
    if ($latency.Count -ne 1000 -or @($latency | Where-Object { $_.sample -notmatch '^\d+$' -or $_.latency_ns -notmatch '^\d+$' -or $_.result_checksum -notmatch '^-?\d+$' }).Count -ne 0) { exit 7 }
    $two64 = [Numerics.BigInteger]::One -shl 64; $two63 = [Numerics.BigInteger]::One -shl 63; $roll = [Numerics.BigInteger]::One
    foreach ($item in $latency) { $roll = ($roll * 31 + [Numerics.BigInteger]::Parse($item.result_checksum)) % $two64 }
    if ($roll -lt 0) { $roll += $two64 }; if ($roll -ge $two63) { $roll -= $two64 }
    if ($roll.ToString() -ne $row.checksum) { exit 8 }
}
exit 0

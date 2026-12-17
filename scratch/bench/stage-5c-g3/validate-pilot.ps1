$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$processPath = Join-Path $root 'pilot-raw\10000-minimal-rep1.csv'
$summaryPath = Join-Path $root 'query-e2e-stage-5c-g3-pilot-summary.csv'
$processRows = Get-Content $processPath | Where-Object { $_ -notlike '#*' } | ConvertFrom-Csv
$summaryRows = Import-Csv $summaryPath
$checks = [ordered]@{}
$applicable = @($processRows | Where-Object status -eq 'OK')
$na = @($processRows | Where-Object status -eq 'NOT_APPLICABLE')
$checks['applicable_rows_present'] = $applicable.Count -gt 0
$checks['warmups_exactly_10'] = @($applicable | Where-Object { [int]$_.warmups -ne 10 }).Count -eq 0
$checks['samples_exactly_32'] = @($applicable | Where-Object { [int]$_.samples -ne 32 }).Count -eq 0
$checks['checksums_non_empty'] = @($applicable | Where-Object { [string]::IsNullOrWhiteSpace($_.checksum) }).Count -eq 0
$checks['na_explicit_and_empty'] = $na.Count -gt 0 -and @($na | Where-Object { $_.status -ne 'NOT_APPLICABLE' -or ($_.p50_ns -or $_.samples -or $_.warmups -or $_.checksum) }).Count -eq 0
$checks['csv_types_valid'] = @($applicable | Where-Object { $_.entries -notmatch '^\d+$' -or $_.repetition -notmatch '^\d+$' -or $_.samples -notmatch '^\d+$' -or $_.warmups -notmatch '^\d+$' -or $_.checksum -notmatch '^-?\d+$' }).Count -eq 0
$keys = $processRows | ForEach-Object { "$($_.entries)|$($_.shape)|$($_.repetition)|$($_.query)" }
$checks['summary_row_keys_match'] = (@($summaryRows | ForEach-Object { "$($_.entries)|$($_.shape)|$($_.repetition)|$($_.query)" }) -join ';') -eq ($keys -join ';')
$fields = 'status','samples','warmups','checksum'
$checks['summary_values_match'] = $true
foreach ($p in $processRows) { $s = $summaryRows | Where-Object { $_.entries -eq $p.entries -and $_.shape -eq $p.shape -and $_.repetition -eq $p.repetition -and $_.query -eq $p.query }; foreach ($f in $fields) { if ($null -eq $s -or ([string]$s.$f) -ne ([string]$p.$f)) { $checks['summary_values_match'] = $false } } }
$checks['raw_latency_counts_and_checksums'] = $true
$two64 = [System.Numerics.BigInteger]::One -shl 64
$two63 = [System.Numerics.BigInteger]::One -shl 63
foreach ($p in $applicable) {
    $latencyPath = Join-Path $root ("pilot-raw\10000-minimal-rep1-{0}-latency-ns.csv" -f $p.query)
    $latency = @(Import-Csv $latencyPath)
    if ($latency.Count -ne [int]$p.samples -or @($latency | Where-Object { [string]::IsNullOrWhiteSpace($_.result_checksum) }).Count -ne 0) { $checks['raw_latency_counts_and_checksums'] = $false; continue }
    $roll = [System.Numerics.BigInteger]::One
    foreach ($l in $latency) { $roll = ($roll * 31 + [System.Numerics.BigInteger]::Parse($l.result_checksum)) % $two64 }
    if ($roll -lt 0) { $roll += $two64 }; if ($roll -ge $two63) { $roll -= $two64 }
    if ($roll.ToString() -ne $p.checksum) { $checks['raw_latency_counts_and_checksums'] = $false }
}
$checks.GetEnumerator() | ForEach-Object { "{0}={1}" -f $_.Key, $(if ($_.Value) { 'PASS' } else { 'FAIL' }) }
if (@($checks.GetEnumerator() | Where-Object { -not $_.Value }).Count -gt 0) { exit 1 }

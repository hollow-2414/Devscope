$ErrorActionPreference = 'Stop'
$java21 = 'C:\Users\amank\.jdks\ms-21.0.12\bin'
$root = 'C:\Users\amank\Desktop\developer_project'
$bench = Join-Path $root 'scratch\bench'
$classes = Join-Path $bench 'classes-compact'
$cp = @(
    $classes,
    (Join-Path $root 'devscope-storage\target\devscope-storage-0.1.0-SNAPSHOT.jar'),
    (Join-Path $root 'devscope-evidence\target\devscope-evidence-0.1.0-SNAPSHOT.jar'),
    (Join-Path $root 'devscope-core\target\devscope-core-0.1.0-SNAPSHOT.jar'),
    (Join-Path $root 'devscope-api\target\devscope-api-0.1.0-SNAPSHOT.jar')
) -join ';'

New-Item -ItemType Directory -Force -Path $classes | Out-Null
$javacArgs = Join-Path $bench 'javac-compact.args'
@('-encoding', 'UTF-8', '--release', '21', '--class-path', $cp, '-d', $classes, (Join-Path $bench 'LocalMetadataIndexMemoryBench.java')) | Set-Content -Encoding ascii $javacArgs
& (Join-Path $java21 'javac.exe') "@$javacArgs"

$out = Join-Path $bench 'index-memory-compact-results.csv'
$raw = Join-Path $bench 'index-memory-compact-raw.log'
'entries,shape,rep,emptyUsed,preSnapshotUsed,publishedUsed,preSnapshotDelta,publishedDelta,preBytesPerEntry,publishedBytesPerEntry,entryRefs,eventIdKeys,bundleKeys,traceKeys,transactionKeys,correlationKeys,entityKeys' | Set-Content $out
foreach ($shape in @('minimal', 'duplicate', 'full')) {
    foreach ($size in @(10000, 25000, 50000, 100000)) {
        foreach ($rep in 1..5) {
            $line = & (Join-Path $java21 'java.exe') '-Xms512m' '-Xmx512m' '-XX:+UseSerialGC' '-XX:+UseCompressedOops' '-cp' $cp 'LocalMetadataIndexMemoryBench' $size $shape $rep
            $line | Tee-Object -FilePath $raw -Append
            $line = [string]$line
            if ($line -notmatch '^RESULT ') { throw "Unexpected benchmark output: $line" }
            $fields = @{}
            foreach ($token in ($line -replace '^RESULT ', '').Split(' ')) { $pair = $token.Split('=', 2); $fields[$pair[0]] = $pair[1] }
            ($fields['entries'], $fields['shape'], $fields['rep'], $fields['emptyUsed'], $fields['preSnapshotUsed'], $fields['publishedUsed'], $fields['preSnapshotDelta'], $fields['publishedDelta'], $fields['preBytesPerEntry'], $fields['publishedBytesPerEntry'], $fields['entryRefs'], $fields['eventIdKeys'], $fields['bundleKeys'], $fields['traceKeys'], $fields['transactionKeys'], $fields['correlationKeys'], $fields['entityKeys']) -join ',' | Add-Content $out
        }
    }
}

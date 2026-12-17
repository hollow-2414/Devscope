$ErrorActionPreference = 'Stop'
$java21 = 'C:\Users\amank\.jdks\ms-21.0.12\bin'
$root = 'C:\Users\amank\Desktop\developer_project'
$bench = Join-Path $root 'scratch\bench'
$classes = Join-Path $bench 'classes'
$cp = @(
    $classes,
    (Join-Path $root 'devscope-storage\target\devscope-storage-0.1.0-SNAPSHOT.jar'),
    (Join-Path $root 'devscope-evidence\target\devscope-evidence-0.1.0-SNAPSHOT.jar'),
    (Join-Path $root 'devscope-core\target\devscope-core-0.1.0-SNAPSHOT.jar'),
    (Join-Path $root 'devscope-api\target\devscope-api-0.1.0-SNAPSHOT.jar')
) -join ';'

New-Item -ItemType Directory -Force -Path $classes | Out-Null
$javacArgs = Join-Path $bench 'javac.args'
@("-encoding", "UTF-8", "--release", "21", "--class-path", $cp, "-d", $classes, (Join-Path $bench 'LocalMetadataIndexMemoryBench.java')) | Set-Content -Encoding ascii $javacArgs
& (Join-Path $java21 'javac.exe') "@$javacArgs"

$sizes = @(10000, 25000, 50000, 100000)
$shapes = @('minimal', 'duplicate', 'full')
$repetitions = 5
$out = Join-Path $bench 'index-memory-results.csv'
'entries,shape,rep,emptyUsed,preSnapshotUsed,publishedUsed,preSnapshotDelta,publishedDelta,preBytesPerEntry,publishedBytesPerEntry,entryRefs,eventIdKeys,bundleKeys,traceKeys,transactionKeys,correlationKeys,entityKeys' | Set-Content $out
foreach ($shape in $shapes) {
    foreach ($size in $sizes) {
        foreach ($rep in 1..$repetitions) {
            $line = & (Join-Path $java21 'java.exe') '-Xms512m' '-Xmx512m' '-XX:+UseSerialGC' '-XX:+UseCompressedOops' '-cp' $cp 'LocalMetadataIndexMemoryBench' $size $shape $rep
            $line | Tee-Object -FilePath (Join-Path $bench 'index-memory-raw.log') -Append
            $line = [string]$line
            if ($line -notmatch '^RESULT ') { throw "Unexpected benchmark output: $line" }
            $fields = @{}
            foreach ($token in ($line -replace '^RESULT ', '').Split(' ')) {
                $pair = $token.Split('=', 2)
                $fields[$pair[0]] = $pair[1]
            }
            ($fields['entries'], $fields['shape'], $fields['rep'], $fields['emptyUsed'], $fields['preSnapshotUsed'], $fields['publishedUsed'], $fields['preSnapshotDelta'], $fields['publishedDelta'], $fields['preBytesPerEntry'], $fields['publishedBytesPerEntry'], $fields['entryRefs'], $fields['eventIdKeys'], $fields['bundleKeys'], $fields['traceKeys'], $fields['transactionKeys'], $fields['correlationKeys'], $fields['entityKeys']) -join ',' | Add-Content $out
        }
    }
}

$full100k = Join-Path $bench 'heapdump-full-100k.hprof'
$histogram = Join-Path $bench 'heap-histogram-full-100k.txt'
$pidFile = Join-Path $bench 'heapdump-full-100k.pid'
$proc = Start-Process -FilePath (Join-Path $java21 'java.exe') -ArgumentList @('-Xms512m','-Xmx512m','-XX:+UseSerialGC','-XX:+UseCompressedOops','-cp',$cp,'LocalMetadataIndexMemoryBench','100000','full','heapdump') -PassThru -RedirectStandardOutput (Join-Path $bench 'heapdump-full-100k.out') -RedirectStandardError (Join-Path $bench 'heapdump-full-100k.err')
$proc.Id | Set-Content $pidFile
Start-Sleep -Milliseconds 500
& (Join-Path $java21 'jcmd.exe') $proc.Id GC.class_histogram | Set-Content $histogram
& (Join-Path $java21 'jcmd.exe') $proc.Id GC.heap_dump $full100k | Add-Content (Join-Path $bench 'heapdump-full-100k.jcmd.log')
Wait-Process -Id $proc.Id

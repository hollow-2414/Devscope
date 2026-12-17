package io.devscope.storage.segment;

import io.devscope.storage.config.PlatformStoragePathProvider;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Startup crash-recovery scanner for {@code .dse} segments.
 * Preserves valid prior records, quarantines damaged tails or corrupt files into
 * {@code quarantine/}, and emits explicit {@link RecoveryWarning}s.
 */
public final class SegmentRecovery {

    private final SegmentReader reader;

    public SegmentRecovery(int maxPayloadBytes) {
        this.reader = new SegmentReader(maxPayloadBytes);
    }

    public RecoveryResult recover(PlatformStoragePathProvider paths) throws IOException {
        Objects.requireNonNull(paths, "paths must not be null");
        List<RecoveryWarning> warnings = new ArrayList<>();
        List<RecoveredSegment> recoveredSegments = new ArrayList<>();

        // Clean up / quarantine any leftover .tmp files from crashed segment creation
        try (Stream<Path> stream = Files.list(paths.segmentsDir())) {
            List<Path> tmpFiles = stream
                .filter(p -> p.getFileName().toString().endsWith(".dse.tmp"))
                .sorted()
                .toList();
            for (Path tmp : tmpFiles) {
                Path qTarget = paths.quarantineDir().resolve(tmp.getFileName() + ".abandoned");
                Files.move(tmp, qTarget, StandardCopyOption.REPLACE_EXISTING);
                warnings.add(new RecoveryWarning(-1L, tmp.getFileName().toString(), "Quarantined abandoned tmp segment"));
            }
        }

        List<Path> segmentFiles;
        try (Stream<Path> stream = Files.list(paths.segmentsDir())) {
            segmentFiles = stream
                .filter(p -> p.getFileName().toString().endsWith(".dse"))
                .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                .toList();
        }

        for (Path segPath : segmentFiles) {
            String fileName = segPath.getFileName().toString();
            try {
                SegmentReader.SegmentScanResult scan = reader.scanSegment(segPath, -1L);
                if (scan.truncationReason() != null) {
                    quarantineDamagedTail(segPath, paths.quarantineDir(), scan.validEndOffset());
                    warnings.add(new RecoveryWarning(
                        scan.header().segmentId(),
                        fileName,
                        scan.truncationReason() + "; quarantined damaged tail and truncated to offset " + scan.validEndOffset()
                    ));
                }
                recoveredSegments.add(new RecoveredSegment(
                    scan.header(),
                    segPath,
                    scan.records(),
                    scan.validEndOffset(),
                    scan.sealed()
                ));
            } catch (SegmentFormat.CorruptSegmentException ex) {
                Path qTarget = paths.quarantineDir().resolve(fileName + ".corrupt");
                Files.move(segPath, qTarget, StandardCopyOption.REPLACE_EXISTING);
                warnings.add(new RecoveryWarning(-1L, fileName, "Quarantined corrupt segment: " + ex.getMessage()));
            }
        }

        return new RecoveryResult(List.copyOf(recoveredSegments), List.copyOf(warnings));
    }

    private static void quarantineDamagedTail(Path segPath, Path quarantineDir, long validEndOffset) throws IOException {
        String fileName = segPath.getFileName().toString();
        Path tailCopy = quarantineDir.resolve(fileName + ".tail.corrupt");
        try (FileChannel src = FileChannel.open(segPath, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            long size = src.size();
            if (size > validEndOffset) {
                int tailBytes = (int) Math.min(Integer.MAX_VALUE, size - validEndOffset);
                ByteBuffer buf = ByteBuffer.allocate(tailBytes);
                long pos = validEndOffset;
                while (buf.hasRemaining()) {
                    int read = src.read(buf, pos);
                    if (read < 0) {
                        break;
                    }
                    pos += read;
                }
                buf.flip();
                try (FileChannel dst = FileChannel.open(
                    tailCopy,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE
                )) {
                    while (buf.hasRemaining()) {
                        dst.write(buf);
                    }
                    dst.force(true);
                }
                src.truncate(validEndOffset);
                src.force(true);
            }
        }
    }

    public record RecoveryWarning(long segmentId, String segmentFile, String message) {
    }

    public record RecoveredSegment(
        SegmentFormat.SegmentHeader header,
        Path path,
        List<SegmentReader.RawSegmentRecord> records,
        long validEndOffset,
        boolean sealed
    ) {
    }

    public record RecoveryResult(List<RecoveredSegment> segments, List<RecoveryWarning> warnings) {
    }
}

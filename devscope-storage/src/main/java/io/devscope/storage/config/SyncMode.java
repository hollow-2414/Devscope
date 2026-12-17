package io.devscope.storage.config;

/**
 * Flush and fsync durability policy for {@code .dse} segment writes.
 *
 * <p>A record is counted as {@code persisted} in {@code StorageHealthMetrics} only after its
 * segment frame is written and {@code SegmentWriter.sync(SyncMode)} completes without error:
 * under {@link #BATCH_FLUSH} and {@link #FSYNC_PER_BATCH} this implies {@code FileChannel.force}
 * succeeded for the batch; under {@link #FSYNC_ON_ROTATION_AND_SHUTDOWN} it means the record
 * was written to the OS page cache and awaits rotation or shutdown {@code force(true)}.</p>
 */
public enum SyncMode {
    /**
     * Flushes OS buffers per batch ({@code FileChannel.force(false)}); process-crash safe,
     * but OS crash/power loss may lose the un-fsynced tail.
     */
    BATCH_FLUSH,
    /**
     * Forces metadata and data to disk per batch ({@code FileChannel.force(true)}).
     */
    FSYNC_PER_BATCH,
    /**
     * Forces to disk only on segment rotation/close and shutdown.
     */
    FSYNC_ON_ROTATION_AND_SHUTDOWN
}

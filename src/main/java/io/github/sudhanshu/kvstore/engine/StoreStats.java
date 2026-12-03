package io.github.sudhanshu.kvstore.engine;

/**
 * Snapshot of storage engine metrics.
 */
public record StoreStats(
        int liveKeys,
        long walRecords,
        long walBytes,
        long compactions
) {
}

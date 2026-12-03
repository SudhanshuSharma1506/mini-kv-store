package io.github.sudhanshu.kvstore;

import io.github.sudhanshu.kvstore.engine.WalCorruptionException;
import io.github.sudhanshu.kvstore.engine.WalStorageEngine;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static io.github.sudhanshu.kvstore.Assertions.assertEquals;
import static io.github.sudhanshu.kvstore.Assertions.assertFalse;
import static io.github.sudhanshu.kvstore.Assertions.assertTrue;

final class WalEngineTests {

    void persistsAcrossRestartAndRespectsTtl() throws Exception {
        Path tempDir = Files.createTempDirectory("kv-test-");
        Path wal = tempDir.resolve("test.wal");
        AtomicLong clock = new AtomicLong(10_000L);
        try {
            try (WalStorageEngine engine = new WalStorageEngine(wal, clock::get)) {
                engine.put("alpha", "one");
                engine.put("beta", "two", Duration.ofSeconds(5));
                engine.put("gamma", "three");
                assertTrue(engine.delete("gamma"), "delete existing key");
                assertFalse(engine.delete("missing"), "delete non-existent key");
            }

            try (WalStorageEngine reopened = new WalStorageEngine(wal, clock::get)) {
                assertEquals("one", reopened.get("alpha").orElse(null), "alpha recovered");
                assertEquals("two", reopened.get("beta").orElse(null), "beta recovered before TTL");
                assertTrue(reopened.get("gamma").isEmpty(), "deleted key stays deleted");

                clock.addAndGet(5_000L);
                assertTrue(reopened.get("beta").isEmpty(), "beta expires at exact TTL boundary");
                assertEquals(-2L, reopened.ttlSeconds("beta"), "expired TTL returns -2");
            }
        } finally {
            Files.deleteIfExists(wal);
            Files.deleteIfExists(tempDir);
        }
    }

    void compactionReclaimsTombstonesAndExpiredRecords() throws Exception {
        Path tempDir = Files.createTempDirectory("kv-compact-");
        Path wal = tempDir.resolve("compact.wal");
        AtomicLong clock = new AtomicLong(1_000L);
        try (WalStorageEngine engine = new WalStorageEngine(wal, clock::get)) {
            for (int i = 0; i < 20; i++) {
                engine.put("k" + i, "value-" + i);
            }
            for (int i = 0; i < 15; i++) {
                engine.delete("k" + i);
            }
            engine.put("ephemeral", "gone-soon", Duration.ofSeconds(2));
            long sizeBefore = engine.stats().walBytes();

            clock.addAndGet(3_000L);
            long kept = engine.compact();
            assertEquals(5L, kept, "Only 5 live persistent keys should remain");
            assertTrue(engine.stats().walBytes() < sizeBefore, "Compacted WAL must be smaller");
            assertEquals(List.of("k15", "k16", "k17", "k18", "k19"), engine.keys(), "Live keys preserved");
        } finally {
            Files.deleteIfExists(wal);
            Files.deleteIfExists(tempDir);
        }
    }

    void handlesTornTailAndDetectsChecksumCorruption() throws Exception {
        Path tempDir = Files.createTempDirectory("kv-corrupt-");
        Path wal = tempDir.resolve("corrupt.wal");
        try {
            try (WalStorageEngine engine = new WalStorageEngine(wal)) {
                engine.put("safe", "value");
            }

            // Append incomplete trailing bytes simulating crash mid-write
            long validLen = Files.size(wal);
            try (FileChannel ch = FileChannel.open(wal, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
                ch.write(ByteBuffer.wrap(new byte[]{1, 2, 3, 4, 5}));
            }
            try (WalStorageEngine recovered = new WalStorageEngine(wal)) {
                assertEquals("value", recovered.get("safe").orElse(null), "Valid record recovered despite torn tail");
                assertEquals(validLen, Files.size(wal), "Torn tail truncated cleanly");
            }

            // Flip a byte inside the valid record to trigger CRC32 mismatch
            byte[] bytes = Files.readAllBytes(wal);
            bytes[bytes.length - 1] ^= 0xFF;
            Files.write(wal, bytes);

            boolean threw = false;
            try (WalStorageEngine ignored = new WalStorageEngine(wal)) {
                // Expected to throw WalCorruptionException
            } catch (WalCorruptionException expected) {
                threw = true;
            }
            assertTrue(threw, "Bit flip in WAL frame must throw WalCorruptionException");
        } finally {
            Files.deleteIfExists(wal);
            Files.deleteIfExists(tempDir);
        }
    }
}

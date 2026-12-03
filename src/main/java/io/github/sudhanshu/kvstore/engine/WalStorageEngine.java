package io.github.sudhanshu.kvstore.engine;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.LongSupplier;
import java.util.zip.CRC32;

/**
 * Persistent Write-Ahead Log (WAL) key-value storage engine with CRC32 framing, TTL expiration, and compaction.
 *
 * <p>Binary WAL frame format:
 * {@code [4-byte CRC32][1-byte op (1=PUT, 2=DEL)][8-byte expireAtEpochMs (-1=none)][4-byte keyLen][4-byte valLen][keyBytes][valBytes]}
 */
public final class WalStorageEngine implements AutoCloseable {

    private static final byte OP_PUT = 1;
    private static final byte OP_DEL = 2;
    private static final long NO_EXPIRY = -1L;

    private record Entry(String value, long expireAtMillis) {
        boolean isExpired(long nowMillis) {
            return expireAtMillis != NO_EXPIRY && nowMillis >= expireAtMillis;
        }
    }

    private final Path walPath;
    private final LongSupplier millisClock;
    private final ReentrantReadWriteLock rwLock = new ReentrantReadWriteLock();
    private final Map<String, Entry> index = new HashMap<>();
    private FileChannel walChannel;
    private long walRecords;
    private long compactions;

    public WalStorageEngine(Path walPath) throws IOException {
        this(walPath, System::currentTimeMillis);
    }

    public WalStorageEngine(Path walPath, LongSupplier millisClock) throws IOException {
        this.walPath = Objects.requireNonNull(walPath, "walPath must not be null");
        this.millisClock = Objects.requireNonNull(millisClock, "millisClock must not be null");
        if (walPath.getParent() != null) {
            Files.createDirectories(walPath.getParent());
        }
        recoverFromWal();
        this.walChannel = FileChannel.open(
                walPath,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                StandardOpenOption.APPEND
        );
    }

    public void put(String key, String value) throws IOException {
        put(key, value, null);
    }

    public void put(String key, String value, Duration ttl) throws IOException {
        validateKey(key);
        Objects.requireNonNull(value, "value must not be null");
        if (ttl != null && (ttl.isZero() || ttl.isNegative())) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        rwLock.writeLock().lock();
        try {
            long now = millisClock.getAsLong();
            long expireAt = ttl == null ? NO_EXPIRY : now + ttl.toMillis();
            appendFrame(walChannel, OP_PUT, expireAt, key, value);
            walChannel.force(false);
            walRecords++;
            index.put(key, new Entry(value, expireAt));
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    public Optional<String> get(String key) {
        validateKey(key);
        rwLock.readLock().lock();
        try {
            Entry entry = index.get(key);
            if (entry == null) {
                return Optional.empty();
            }
            if (!entry.isExpired(millisClock.getAsLong())) {
                return Optional.of(entry.value());
            }
        } finally {
            rwLock.readLock().unlock();
        }

        // Lazy delete expired key under write lock.
        rwLock.writeLock().lock();
        try {
            Entry entry = index.get(key);
            if (entry != null && entry.isExpired(millisClock.getAsLong())) {
                index.remove(key);
            }
            return Optional.empty();
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    public boolean delete(String key) throws IOException {
        validateKey(key);
        rwLock.writeLock().lock();
        try {
            Entry existing = index.remove(key);
            if (existing == null || existing.isExpired(millisClock.getAsLong())) {
                return false;
            }
            appendFrame(walChannel, OP_DEL, NO_EXPIRY, key, "");
            walChannel.force(false);
            walRecords++;
            return true;
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    /**
     * Returns remaining TTL in seconds, {@code -1} if persistent, or {@code -2} if missing/expired.
     */
    public long ttlSeconds(String key) {
        validateKey(key);
        rwLock.readLock().lock();
        try {
            Entry entry = index.get(key);
            if (entry == null) {
                return -2L;
            }
            if (entry.expireAtMillis() == NO_EXPIRY) {
                return -1L;
            }
            long remainingMs = entry.expireAtMillis() - millisClock.getAsLong();
            return remainingMs <= 0 ? -2L : (remainingMs + 999) / 1000;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    public List<String> keys() {
        rwLock.readLock().lock();
        try {
            long now = millisClock.getAsLong();
            List<String> live = new ArrayList<>();
            for (var entry : index.entrySet()) {
                if (!entry.getValue().isExpired(now)) {
                    live.add(entry.getKey());
                }
            }
            live.sort(String::compareTo);
            return List.copyOf(live);
        } finally {
            rwLock.readLock().unlock();
        }
    }

    /**
     * Rewrites only live, non-expired entries to a fresh WAL segment and swaps atomically.
     */
    public long compact() throws IOException {
        rwLock.writeLock().lock();
        try {
            long now = millisClock.getAsLong();
            index.entrySet().removeIf(e -> e.getValue().isExpired(now));

            Path tmpWal = walPath.resolveSibling(walPath.getFileName() + ".compact.tmp");
            Files.deleteIfExists(tmpWal);
            long written = 0;
            try (FileChannel tmpChannel = FileChannel.open(
                    tmpWal, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                for (var entry : index.entrySet()) {
                    appendFrame(tmpChannel, OP_PUT, entry.getValue().expireAtMillis(),
                            entry.getKey(), entry.getValue().value());
                    written++;
                }
                tmpChannel.force(true);
            }

            walChannel.close();
            try {
                Files.move(tmpWal, walPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(tmpWal, walPath, StandardCopyOption.REPLACE_EXISTING);
            }
            this.walChannel = FileChannel.open(
                    walPath,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.APPEND
            );
            this.walRecords = written;
            this.compactions++;
            return written;
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    public StoreStats stats() throws IOException {
        rwLock.readLock().lock();
        try {
            long now = millisClock.getAsLong();
            int live = 0;
            for (Entry e : index.values()) {
                if (!e.isExpired(now)) {
                    live++;
                }
            }
            long size = Files.exists(walPath) ? Files.size(walPath) : 0L;
            return new StoreStats(live, walRecords, size, compactions);
        } finally {
            rwLock.readLock().unlock();
        }
    }

    @Override
    public void close() throws IOException {
        rwLock.writeLock().lock();
        try {
            if (walChannel != null && walChannel.isOpen()) {
                walChannel.close();
            }
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    private void recoverFromWal() throws IOException {
        if (!Files.exists(walPath)) {
            return;
        }
        long now = millisClock.getAsLong();
        long validOffset = 0L;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(walPath)))) {
            while (true) {
                int expectedCrc;
                try {
                    expectedCrc = in.readInt();
                } catch (EOFException cleanEnd) {
                    break;
                }
                try {
                    byte op = in.readByte();
                    long expireAt = in.readLong();
                    int keyLen = in.readInt();
                    int valLen = in.readInt();
                    if (keyLen < 0 || valLen < 0 || keyLen > 16_777_216 || valLen > 67_108_864) {
                        throw new WalCorruptionException("Corrupt WAL frame lengths at record #" + (walRecords + 1));
                    }
                    byte[] keyBytes = in.readNBytes(keyLen);
                    byte[] valBytes = in.readNBytes(valLen);
                    if (keyBytes.length != keyLen || valBytes.length != valLen) {
                        // Torn trailing write during crash: stop replay at last valid frame.
                        break;
                    }

                    int actualCrc = computeCrc(op, expireAt, keyBytes, valBytes);
                    if (actualCrc != expectedCrc) {
                        throw new WalCorruptionException("CRC32 mismatch at WAL record #" + (walRecords + 1));
                    }

                    String key = new String(keyBytes, StandardCharsets.UTF_8);
                    if (op == OP_PUT) {
                        String val = new String(valBytes, StandardCharsets.UTF_8);
                        Entry entry = new Entry(val, expireAt);
                        if (!entry.isExpired(now)) {
                            index.put(key, entry);
                        } else {
                            index.remove(key);
                        }
                    } else if (op == OP_DEL) {
                        index.remove(key);
                    } else {
                        throw new WalCorruptionException("Unknown WAL opcode: " + op);
                    }

                    walRecords++;
                    validOffset += 4L + 1L + 8L + 4L + 4L + keyLen + valLen;
                } catch (EOFException tornTail) {
                    // Truncated trailing record after an ungraceful shutdown.
                    break;
                }
            }
        }

        // Trim any incomplete trailing bytes left by a crash.
        if (Files.size(walPath) > validOffset) {
            try (FileChannel trunc = FileChannel.open(walPath, StandardOpenOption.WRITE)) {
                trunc.truncate(validOffset);
            }
        }
    }

    private static void appendFrame(FileChannel channel, byte op, long expireAt, String key, String value)
            throws IOException {
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        byte[] valBytes = value.getBytes(StandardCharsets.UTF_8);
        int crc = computeCrc(op, expireAt, keyBytes, valBytes);

        ByteArrayOutputStream baos = new ByteArrayOutputStream(21 + keyBytes.length + valBytes.length);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeInt(crc);
            out.writeByte(op);
            out.writeLong(expireAt);
            out.writeInt(keyBytes.length);
            out.writeInt(valBytes.length);
            out.write(keyBytes);
            out.write(valBytes);
        }
        ByteBuffer buffer = ByteBuffer.wrap(baos.toByteArray());
        while (buffer.hasRemaining()) {
            channel.write(buffer);
        }
    }

    private static int computeCrc(byte op, long expireAt, byte[] keyBytes, byte[] valBytes) {
        CRC32 crc = new CRC32();
        crc.update(op);
        ByteBuffer longBuf = ByteBuffer.allocate(16)
                .putLong(expireAt)
                .putInt(keyBytes.length)
                .putInt(valBytes.length);
        crc.update(longBuf.array());
        crc.update(keyBytes);
        crc.update(valBytes);
        return (int) crc.getValue();
    }

    private static void validateKey(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("key must not be blank");
        }
    }
}

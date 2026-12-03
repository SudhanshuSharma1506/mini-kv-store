package io.github.sudhanshu.kvstore.engine;

import java.io.IOException;

/**
 * Raised when WAL replay detects a CRC32 checksum mismatch or invalid frame header.
 */
public final class WalCorruptionException extends IOException {

    public WalCorruptionException(String message) {
        super(message);
    }
}

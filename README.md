# MiniKVStore

[![CI](https://github.com/SudhanshuSharma1506/mini-kv-store/actions/workflows/ci.yml/badge.svg)](https://github.com/SudhanshuSharma1506/mini-kv-store/actions/workflows/ci.yml)
![Java](https://img.shields.io/badge/Java-25%20LTS-orange)
![License](https://img.shields.io/badge/License-MIT-blue)

A zero-dependency, crash-safe **Write-Ahead Log (WAL) key-value storage engine and virtual-thread TCP server** built in pure Java 25.

---

## Key Engineering Features

- **CRC32-Framed Binary WAL**: Every `PUT` and `DEL` is persisted with `[CRC32 | Op | ExpireAt | KeyLen | ValLen | Key | Value]` and flushed via `FileChannel.force`.
- **Crash Recovery**: Replays the WAL on startup, safely truncates incomplete trailing writes after a sudden crash, and raises `WalCorruptionException` on mid-log checksum mismatches.
- **TTL Expiration & Online Compaction**: Supports per-key expiration (`EX <seconds>`) and atomic WAL compaction (`compact()`) that strips tombstones and expired entries.
- **Virtual-Thread TCP Server & CLI**: Concurrent `ServerSocket` server powered by `Executors.newVirtualThreadPerTaskExecutor()` with a clean line protocol (`PING`, `SET`, `GET`, `DEL`, `TTL`, `KEYS`, `COMPACT`, `STATS`, `QUIT`).

---

## Architecture

```mermaid
flowchart LR
    C["TCP Client / CLI"] --> S["KvTcpServer (Virtual Threads)"]
    S --> E["WalStorageEngine (ReentrantReadWriteLock)"]
    E --> M["In-Memory HashMap Index"]
    E --> W["Binary WAL File (CRC32 + FileChannel.force)"]
    E --> K["Atomic Compaction (.compact.tmp -> ATOMIC_MOVE)"]
```

---

## Quick Start

### Build, Test & Run Demo

**Windows (PowerShell):**
```powershell
.\scripts\build.ps1 -RunDemo
```

**Linux / macOS:**
```bash
chmod +x scripts/build.sh
./scripts/build.sh
java -cp out/main io.github.sudhanshu.kvstore.Main demo
```

### Start TCP Server & Connect via CLI

```bash
# Terminal 1: Start server
java -cp out/main io.github.sudhanshu.kvstore.Main serve --port 6380 --wal data/kvstore.wal

# Terminal 2: Interactive client
java -cp out/main io.github.sudhanshu.kvstore.Main cli --host 127.0.0.1 --port 6380
```

Example session:
```text
kv> PING
PONG
kv> SET service:auth "v2.4.1" EX 120
OK
kv> GET service:auth
VALUE v2.4.1
kv> TTL service:auth
TTL 119
kv> COMPACT
COMPACTED 1
kv> QUIT
OK BYE
```

---

## License

MIT License — see [LICENSE](LICENSE).

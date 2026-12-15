<p align="center">
  <img src="assets/banner.svg" alt="MiniKVStore — Crash-Safe WAL Storage Engine & Virtual-Thread TCP Server" width="100%" />
</p>

<p align="center">
  <a href="https://github.com/SudhanshuSharma1506/mini-kv-store/actions/workflows/ci.yml">
    <img src="https://img.shields.io/github/actions/workflow/status/SudhanshuSharma1506/mini-kv-store/ci.yml?branch=main&style=for-the-badge&color=090C1A&labelColor=FF1E56&logo=githubactions&logoColor=white" alt="CI Status" />
  </a>
  <img src="https://img.shields.io/badge/Java-25%20LTS-090C1A?style=for-the-badge&logo=openjdk&logoColor=00F0FF&labelColor=090C1A" alt="Java 25 LTS" />
  <img src="https://img.shields.io/badge/Dependencies-Zero-090C1A?style=for-the-badge&labelColor=FFBE0B&color=090C1A" alt="Zero Dependencies" />
  <img src="https://img.shields.io/badge/License-MIT-090C1A?style=for-the-badge&labelColor=00F0FF&color=090C1A" alt="MIT License" />
</p>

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

## Binary WAL Frame Format

Every mutation appends a self-contained checksummed frame to the WAL file:

| Offset | Size | Field | Description |
| :--- | :--- | :--- | :--- |
| `0` | `4 B` | `CRC32` | Unsigned 32-bit checksum over `[Op .. Value]` |
| `4` | `1 B` | `Op` | Operation code (`1 = PUT`, `2 = DEL`) |
| `5` | `8 B` | `ExpireAt` | Epoch milliseconds (`-1` when no TTL) |
| `13` | `4 B` | `KeyLen` | UTF-8 key byte length |
| `17` | `4 B` | `ValLen` | UTF-8 value byte length (`0` for `DEL`) |
| `21` | `KeyLen` | `Key` | UTF-8 key bytes |
| `21 + KeyLen` | `ValLen` | `Value` | UTF-8 value bytes |

> **Crash Guarantee**: Incomplete trailing bytes from a mid-write crash are automatically truncated on recovery; mid-log checksum mismatches throw `WalCorruptionException`.

---

## TCP Line Protocol

| Command | Syntax | Response |
| :--- | :--- | :--- |
| `PING` | `PING` | `PONG` |
| `SET` | `SET <key> <value> [EX <seconds>]` | `OK` |
| `GET` | `GET <key>` | `VALUE <value>` or `NIL` |
| `DEL` | `DEL <key>` | `DELETED 1` or `DELETED 0` |
| `TTL` | `TTL <key>` | `TTL <seconds>` (`-1` none, `-2` missing) |
| `KEYS` | `KEYS` | `KEYS <k1> <k2> ...` or `KEYS (empty)` |
| `COMPACT` | `COMPACT` | `COMPACTED <recordsWritten>` |
| `STATS` | `STATS` | `STATS liveKeys=... walRecords=... walBytes=... compactions=...` |
| `QUIT` | `QUIT` | `OK BYE` |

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

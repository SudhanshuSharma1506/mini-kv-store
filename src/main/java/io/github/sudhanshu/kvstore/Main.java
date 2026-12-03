package io.github.sudhanshu.kvstore;

import io.github.sudhanshu.kvstore.engine.WalStorageEngine;
import io.github.sudhanshu.kvstore.net.KvTcpServer;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

/**
 * CLI entrypoint for MiniKVStore (demo, TCP server, and interactive TCP client).
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0 || "help".equals(args[0]) || "--help".equals(args[0])) {
            printUsage();
            return;
        }
        switch (args[0]) {
            case "demo" -> runDemo();
            case "serve" -> runServer(args);
            case "cli" -> runClient(args);
            default -> {
                System.err.println("Unknown command: " + args[0]);
                printUsage();
                System.exit(1);
            }
        }
    }

    private static void runDemo() throws Exception {
        Path tempDir = Files.createTempDirectory("mini-kv-demo-");
        Path wal = tempDir.resolve("demo.wal");
        AtomicLong clock = new AtomicLong(1_000_000L);

        System.out.println("=== MiniKVStore WAL + Compaction + TTL Demo ===");
        try (WalStorageEngine engine = new WalStorageEngine(wal, clock::get)) {
            engine.put("service:auth", "v2.4.1");
            engine.put("session:u101", "active", Duration.ofSeconds(30));
            engine.put("temp:flag", "enabled");
            engine.delete("temp:flag");
            System.out.println("Before crash recovery : " + engine.stats());
        }

        // Reopen WAL to demonstrate crash recovery
        try (WalStorageEngine recovered = new WalStorageEngine(wal, clock::get)) {
            System.out.println("Recovered service:auth -> " + recovered.get("service:auth").orElse("missing"));
            System.out.println("Recovered session:u101 -> " + recovered.get("session:u101").orElse("missing")
                    + " (ttl=" + recovered.ttlSeconds("session:u101") + "s)");
            System.out.println("Recovered temp:flag    -> " + recovered.get("temp:flag").orElse("<deleted>"));

            // Advance clock past TTL and compact WAL
            clock.addAndGet(31_000L);
            long kept = recovered.compact();
            System.out.println("After TTL expiry + compaction (kept=" + kept + "): " + recovered.stats());
        } finally {
            Files.deleteIfExists(wal);
            Files.deleteIfExists(tempDir);
        }
    }

    private static void runServer(String[] args) throws Exception {
        int port = 6380;
        Path wal = Path.of("data/kvstore.wal");
        for (int i = 1; i < args.length; i++) {
            switch (args[i]) {
                case "--port" -> port = Integer.parseInt(args[++i]);
                case "--wal" -> wal = Path.of(args[++i]);
                default -> throw new IllegalArgumentException("Unknown option: " + args[i]);
            }
        }
        try (WalStorageEngine engine = new WalStorageEngine(wal);
             KvTcpServer server = new KvTcpServer(port, engine)) {
            server.startAsync();
            System.out.printf("MiniKVStore TCP server listening on 127.0.0.1:%d (wal=%s)%n", server.port(), wal);
            Thread.currentThread().join();
        }
    }

    private static void runClient(String[] args) throws Exception {
        String host = "127.0.0.1";
        int port = 6380;
        for (int i = 1; i < args.length; i++) {
            switch (args[i]) {
                case "--host" -> host = args[++i];
                case "--port" -> port = Integer.parseInt(args[++i]);
                default -> throw new IllegalArgumentException("Unknown option: " + args[i]);
            }
        }
        try (Socket socket = new Socket(host, port);
             BufferedReader serverIn = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
             BufferedWriter serverOut = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
             BufferedReader userIn = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            System.out.println("Connected to MiniKVStore at " + host + ":" + port + " (type QUIT to exit)");
            String line;
            while (true) {
                System.out.print("kv> ");
                line = userIn.readLine();
                if (line == null) {
                    break;
                }
                serverOut.write(line);
                serverOut.newLine();
                serverOut.flush();
                String reply = serverIn.readLine();
                if (reply == null) {
                    break;
                }
                System.out.println(reply);
                if ("OK BYE".equals(reply)) {
                    break;
                }
            }
        }
    }

    private static void printUsage() {
        System.out.println("""
                mini-kv-store — Persistent WAL Key-Value Store in Pure Java 25

                Usage:
                  Main demo
                  Main serve [--port 6380] [--wal data/kvstore.wal]
                  Main cli [--host 127.0.0.1] [--port 6380]
                """);
    }
}

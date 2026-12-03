package io.github.sudhanshu.kvstore.net;

import io.github.sudhanshu.kvstore.engine.StoreStats;
import io.github.sudhanshu.kvstore.engine.WalStorageEngine;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Virtual-thread TCP server exposing a Redis-inspired line protocol over {@link WalStorageEngine}.
 */
public final class KvTcpServer implements AutoCloseable {

    private final WalStorageEngine engine;
    private final ServerSocket serverSocket;
    private final ExecutorService executor;
    private volatile boolean running;

    public KvTcpServer(int port, WalStorageEngine engine) throws IOException {
        this.engine = engine;
        this.serverSocket = new ServerSocket(port, 50, InetAddress.getByName("127.0.0.1"));
        this.executor = Executors.newVirtualThreadPerTaskExecutor();
    }

    public int port() {
        return serverSocket.getLocalPort();
    }

    public void startAsync() {
        running = true;
        executor.submit(() -> {
            while (running && !serverSocket.isClosed()) {
                try {
                    Socket client = serverSocket.accept();
                    executor.submit(() -> handleClient(client));
                } catch (IOException ex) {
                    if (running) {
                        System.err.println("Accept error: " + ex.getMessage());
                    }
                }
            }
        });
    }

    private void handleClient(Socket socket) {
        try (socket;
             BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
             BufferedWriter out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                List<String> tokens;
                try {
                    tokens = CommandParser.tokenize(line);
                } catch (IllegalArgumentException ex) {
                    writeLine(out, "ERR " + ex.getMessage());
                    continue;
                }
                if (tokens.isEmpty()) {
                    continue;
                }
                String cmd = tokens.getFirst().toUpperCase(Locale.ROOT);
                if ("QUIT".equals(cmd)) {
                    writeLine(out, "OK BYE");
                    break;
                }
                String response = executeCommand(cmd, tokens);
                writeLine(out, response);
            }
        } catch (IOException ignored) {
            // Client disconnected.
        }
    }

    String executeCommand(String cmd, List<String> tokens) throws IOException {
        return switch (cmd) {
            case "PING" -> "PONG";
            case "SET" -> handleSet(tokens);
            case "GET" -> {
                if (tokens.size() != 2) {
                    yield "ERR usage: GET <key>";
                }
                yield engine.get(tokens.get(1)).map(v -> "VALUE " + v).orElse("NIL");
            }
            case "DEL" -> {
                if (tokens.size() != 2) {
                    yield "ERR usage: DEL <key>";
                }
                yield engine.delete(tokens.get(1)) ? "DELETED 1" : "DELETED 0";
            }
            case "TTL" -> {
                if (tokens.size() != 2) {
                    yield "ERR usage: TTL <key>";
                }
                yield "TTL " + engine.ttlSeconds(tokens.get(1));
            }
            case "KEYS" -> {
                List<String> keys = engine.keys();
                yield keys.isEmpty() ? "KEYS (empty)" : "KEYS " + String.join(" ", keys);
            }
            case "COMPACT" -> "COMPACTED " + engine.compact();
            case "STATS" -> {
                StoreStats s = engine.stats();
                yield String.format("STATS liveKeys=%d walRecords=%d walBytes=%d compactions=%d",
                        s.liveKeys(), s.walRecords(), s.walBytes(), s.compactions());
            }
            default -> "ERR unknown command '" + cmd + "'";
        };
    }

    private String handleSet(List<String> tokens) throws IOException {
        if (tokens.size() == 3) {
            engine.put(tokens.get(1), tokens.get(2));
            return "OK";
        }
        if (tokens.size() == 5 && "EX".equalsIgnoreCase(tokens.get(3))) {
            long seconds = Long.parseLong(tokens.get(4));
            engine.put(tokens.get(1), tokens.get(2), Duration.ofSeconds(seconds));
            return "OK";
        }
        return "ERR usage: SET <key> <value> [EX <seconds>]";
    }

    private static void writeLine(BufferedWriter out, String response) throws IOException {
        out.write(response);
        out.newLine();
        out.flush();
    }

    @Override
    public void close() throws IOException {
        running = false;
        serverSocket.close();
        executor.shutdownNow();
    }
}

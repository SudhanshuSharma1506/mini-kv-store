package io.github.sudhanshu.kvstore;

import io.github.sudhanshu.kvstore.engine.WalStorageEngine;
import io.github.sudhanshu.kvstore.net.CommandParser;
import io.github.sudhanshu.kvstore.net.KvTcpServer;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static io.github.sudhanshu.kvstore.Assertions.assertEquals;
import static io.github.sudhanshu.kvstore.Assertions.assertTrue;

final class TcpServerTests {

    void tokenizesQuotedCommands() {
        List<String> tokens = CommandParser.tokenize("SET greeting \"hello world\" EX 30");
        assertEquals(List.of("SET", "greeting", "hello world", "EX", "30"), tokens, "Quoted tokenization");
    }

    void servesCommandsOverTcpWithVirtualThreads() throws Exception {
        Path tempDir = Files.createTempDirectory("kv-tcp-");
        Path wal = tempDir.resolve("tcp.wal");
        try (WalStorageEngine engine = new WalStorageEngine(wal);
             KvTcpServer server = new KvTcpServer(0, engine)) {
            server.startAsync();

            try (Socket socket = new Socket("127.0.0.1", server.port());
                 BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                 BufferedWriter out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))) {

                assertEquals("PONG", send(out, in, "PING"), "PING");
                assertEquals("OK", send(out, in, "SET msg \"hello kv\" EX 60"), "SET with quotes + EX");
                assertEquals("VALUE hello kv", send(out, in, "GET msg"), "GET");
                assertTrue(send(out, in, "TTL msg").startsWith("TTL "), "TTL");
                assertTrue(send(out, in, "STATS").contains("liveKeys=1"), "STATS");
                assertEquals("COMPACTED 1", send(out, in, "COMPACT"), "COMPACT");
                assertEquals("DELETED 1", send(out, in, "DEL msg"), "DEL");
                assertEquals("NIL", send(out, in, "GET msg"), "GET deleted");
                assertEquals("OK BYE", send(out, in, "QUIT"), "QUIT");
            }
        } finally {
            Files.deleteIfExists(wal);
            Files.deleteIfExists(tempDir);
        }
    }

    private static String send(BufferedWriter out, BufferedReader in, String cmd) throws Exception {
        out.write(cmd);
        out.newLine();
        out.flush();
        return in.readLine();
    }
}

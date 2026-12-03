package io.github.sudhanshu.kvstore.net;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits CLI/TCP command lines into tokens, supporting double-quoted arguments with escapes.
 */
public final class CommandParser {

    private CommandParser() {
    }

    public static List<String> tokenize(String line) {
        if (line == null || line.isBlank()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        boolean tokenStarted = false;

        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inQuotes) {
                if (c == '\\' && i + 1 < line.length()) {
                    current.append(line.charAt(++i));
                } else if (c == '"') {
                    inQuotes = false;
                } else {
                    current.append(c);
                }
            } else if (Character.isWhitespace(c)) {
                if (tokenStarted) {
                    tokens.add(current.toString());
                    current.setLength(0);
                    tokenStarted = false;
                }
            } else if (c == '"') {
                inQuotes = true;
                tokenStarted = true;
            } else {
                current.append(c);
                tokenStarted = true;
            }
        }
        if (inQuotes) {
            throw new IllegalArgumentException("Unterminated quoted string");
        }
        if (tokenStarted) {
            tokens.add(current.toString());
        }
        return List.copyOf(tokens);
    }
}

package com.suda1088.agent2api;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/** Bounded log reads and best-effort redaction. Review before sharing any diagnostic output. */
public final class DiagnosticText {
    private DiagnosticText() {}

    public static String tail(File file, int maxBytes, int maxLines) throws java.io.IOException {
        if (!file.exists()) return "（暂无日志）";
        if (maxBytes <= 0 || maxLines <= 0) throw new IllegalArgumentException("Invalid log limits");
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            long start = Math.max(0L, in.length() - maxBytes);
            in.seek(start);
            byte[] data = new byte[(int) Math.min(maxBytes, in.length() - start)];
            in.readFully(data);
            String text = new String(data, StandardCharsets.UTF_8);
            if (start > 0) {
                int newline = text.indexOf('\n');
                text = newline >= 0 ? text.substring(newline + 1) : "（末尾单行过长，已省略）";
            }
            String[] lines = text.split("\n", -1);
            StringBuilder out = new StringBuilder();
            for (int i = Math.max(0, lines.length - maxLines); i < lines.length; i++) {
                if (out.length() > 0) out.append('\n');
                out.append(lines[i]);
            }
            return out.toString();
        }
    }

    public static String redact(String text) {
        if (text == null) return "";
        return text
            .replaceAll("(?i)(authorization\\s*[:=]\\s*(?:bearer\\s+)?)[^\\s,;]+", "$1[REDACTED]")
            .replaceAll("(?i)(--token(?:=|\\s+))[^\\s\\\"']+", "$1[REDACTED]")
            .replaceAll("(?i)((?:[\\\"']?)(?:api[_-]?key|access[_-]?token|refresh[_-]?token|tunnel[_-]?token|password|secret|cookie|set-cookie)(?:[\\\"']?)\\s*[:=]\\s*)(?:\\\"[^\\\"]*\\\"|'[^']*'|[^\\s,;]+)", "$1[REDACTED]")
            .replaceAll("\\bsk-[A-Za-z0-9_-]{8,}\\b", "[REDACTED_KEY]");
    }
}
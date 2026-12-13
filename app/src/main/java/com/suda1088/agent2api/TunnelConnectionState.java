package com.suda1088.agent2api;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Android-free reducer for cloudflared human-readable connection events. */
public final class TunnelConnectionState {
    private static final Pattern INDEX = Pattern.compile("connIndex[=\\\": ]+(\\d+)");
    private final Set<String> connected = new HashSet<>();
    public boolean accept(String line) {
        Matcher matcher = INDEX.matcher(line);
        String index = matcher.find() ? matcher.group(1) : "default";
        if (line.contains("Registered tunnel connection") || line.contains("Connection registered")) {
            connected.add(index);
        } else if (line.contains("Connection terminated") || line.contains("Unregistered tunnel connection")
                || line.contains("Serve tunnel error")) {
            connected.remove(index);
        } else if (line.contains("Initiating graceful shutdown") || line.contains("Tunnel server stopped")) {
            connected.clear();
        }
        return !connected.isEmpty();
    }
}
// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.core.ipc;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Opens authenticated loopback TCP or framed-UDP tunnel sockets to the running
 * tailnet-helper process.
 */
public final class TunnelDialer {
    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final int HANDSHAKE_TIMEOUT_MS = 12_000;

    private final int helperPort;
    private final String token;

    public TunnelDialer(int helperPort, String token) {
        this.helperPort = helperPort;
        this.token = token;
    }

    public Socket openTcp(String remoteHost, int remotePort) throws IOException {
        return openStream("tcp", formatHostPort(remoteHost, remotePort));
    }

    public Socket openUdp(String remoteHost, int remotePort) throws IOException {
        return openStream("udp", formatHostPort(remoteHost, remotePort));
    }

    private Socket openStream(String op, String targetAddr) throws IOException {
        Socket socket = new Socket();
        try {
            socket.setTcpNoDelay(true);
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), helperPort), CONNECT_TIMEOUT_MS);
            socket.setSoTimeout(HANDSHAKE_TIMEOUT_MS);

            JsonObject req = new JsonObject();
            req.addProperty("token", token);
            req.addProperty("op", op);
            req.addProperty("addr", targetAddr);

            OutputStream out = socket.getOutputStream();
            out.write((req.toString() + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();

            // Read exactly up to '\n' without buffering ahead so pipelined raw stream bytes stay intact.
            String replyLine = readLineUnbuffered(socket.getInputStream());
            if (replyLine == null || replyLine.isBlank()) {
                throw new IOException("Helper closed tunnel handshake unexpectedly");
            }
            JsonObject reply = JsonParser.parseString(replyLine).getAsJsonObject();
            if (!reply.has("ok") || !reply.get("ok").getAsBoolean()) {
                String err = reply.has("error") ? reply.get("error").getAsString() : "tunnel refused";
                throw new IOException("Tailnet " + op + " dial to " + targetAddr + " failed: " + err);
            }
            socket.setSoTimeout(0);
            return socket;
        } catch (IOException | RuntimeException e) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            if (e instanceof IOException ioe) {
                throw ioe;
            }
            throw new IOException("Malformed helper reply", e);
        }
    }

    public static String formatHostPort(String host, int port) {
        String h = host.trim();
        if (h.contains(":") && !h.startsWith("[")) {
            return "[" + h + "]:" + port;
        }
        return h + ":" + port;
    }

    private static String readLineUnbuffered(InputStream raw) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        int b;
        while ((b = raw.read()) >= 0) {
            if (b == '\n') {
                return baos.toString(StandardCharsets.UTF_8);
            }
            if (baos.size() >= 16_384) {
                throw new IOException("Helper reply line exceeded limit");
            }
            baos.write(b);
        }
        return baos.size() == 0 ? null : baos.toString(StandardCharsets.UTF_8);
    }
}

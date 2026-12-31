// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.core.slp;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.tailnet.core.ipc.TunnelDialer;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Pure-Java Minecraft Server List Ping (SLP) client routed directly through
 * tailnet-helper's TCP tunnel. Works for modern Java Edition versions (including
 * 26.4.1) without touching Minecraft's client network stack.
 */
public final class MinecraftSlpPinger {
    private static final int TIMEOUT_MS = 2_500;
    private static final int PROTOCOL_PROBE = 775;
    private static final int MAX_STATUS_BYTES = 512 * 1024;
    private static final String FAVICON_PREFIX = "data:image/png;base64,";

    private MinecraftSlpPinger() {
    }

    public record PingResult(
            boolean online,
            String motd,
            String descriptionJson,
            String version,
            int protocolVersion,
            int playersOnline,
            int playersMax,
            long latencyMs,
            byte[] iconBytes,
            String error
    ) {
        public static PingResult offline(String error) {
            return new PingResult(false, "", "", "", -1, 0, 0, -1, null, error == null ? "Offline" : error);
        }
    }

    public static PingResult ping(TunnelDialer dialer, String host, int port) {
        try (Socket socket = dialer.openTcp(host, port)) {
            socket.setSoTimeout(TIMEOUT_MS);
            OutputStream out = socket.getOutputStream();
            DataInputStream in = new DataInputStream(socket.getInputStream());

            // 1. Handshake packet (ID 0x00, next state = 1 [status]).
            ByteArrayOutputStream hs = new ByteArrayOutputStream(64);
            writeVarInt(hs, 0x00);
            writeVarInt(hs, PROTOCOL_PROBE);
            writeString(hs, host);
            hs.write((port >>> 8) & 0xFF);
            hs.write(port & 0xFF);
            writeVarInt(hs, 1);
            sendPacket(out, hs.toByteArray());

            // 2. Status request packet (ID 0x00, empty body).
            sendPacket(out, new byte[]{0x00});

            // 3. Read status response.
            int pktLen = readVarInt(in);
            if (pktLen <= 0 || pktLen > MAX_STATUS_BYTES) {
                return PingResult.offline("Invalid SLP reply size");
            }
            int pktId = readVarInt(in);
            if (pktId != 0x00) {
                return PingResult.offline("Unexpected SLP packet ID " + pktId);
            }
            int jsonLen = readVarInt(in);
            if (jsonLen < 0 || jsonLen > MAX_STATUS_BYTES) {
                return PingResult.offline("Invalid SLP JSON size");
            }
            byte[] jsonBytes = new byte[jsonLen];
            in.readFully(jsonBytes);
            String jsonStr = new String(jsonBytes, StandardCharsets.UTF_8);

            // 4. Measure RTT via Ping/Pong (ID 0x01).
            long startNs = System.nanoTime();
            long rttMs = -1;
            try {
                ByteArrayOutputStream pingBuf = new ByteArrayOutputStream(16);
                DataOutputStream pingOut = new DataOutputStream(pingBuf);
                writeVarInt(pingBuf, 0x01);
                pingOut.writeLong(System.currentTimeMillis());
                sendPacket(out, pingBuf.toByteArray());

                readVarInt(in);
                int pongId = readVarInt(in);
                if (pongId == 0x01) {
                    in.readLong();
                    rttMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
                }
            } catch (IOException ignored) {
                // Some proxies omit pong; still show the server as online.
            }

            return parseStatusJson(jsonStr, rttMs);
        } catch (IOException | RuntimeException e) {
            return PingResult.offline(e.getMessage());
        }
    }

    public static PingResult parseStatusJson(String json, long latencyMs) {
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();

        String version = "";
        int protocol = -1;
        if (root.has("version") && root.get("version").isJsonObject()) {
            JsonObject v = root.getAsJsonObject("version");
            if (v.has("name") && v.get("name").isJsonPrimitive()) {
                version = v.get("name").getAsString();
            }
            if (v.has("protocol") && v.get("protocol").isJsonPrimitive()) {
                protocol = v.get("protocol").getAsInt();
            }
        }

        int online = 0;
        int max = 0;
        if (root.has("players") && root.get("players").isJsonObject()) {
            JsonObject p = root.getAsJsonObject("players");
            if (p.has("online")) online = p.get("online").getAsInt();
            if (p.has("max")) max = p.get("max").getAsInt();
        }

        String motd = "";
        String descJson = "";
        if (root.has("description")) {
            JsonElement desc = root.get("description");
            descJson = desc.toString();
            motd = flattenText(desc).replaceAll("\\s+", " ").trim();
        }

        byte[] iconBytes = null;
        if (root.has("favicon") && root.get("favicon").isJsonPrimitive()) {
            String fav = root.get("favicon").getAsString().trim();
            if (fav.startsWith(FAVICON_PREFIX)) {
                try {
                    String b64 = fav.substring(FAVICON_PREFIX.length()).replaceAll("\\s+", "");
                    iconBytes = Base64.getDecoder().decode(b64);
                } catch (IllegalArgumentException ignored) {
                    iconBytes = null;
                }
            }
        }

        return new PingResult(true, motd, descJson, version, protocol, online, max, latencyMs, iconBytes, "");
    }

    private static String flattenText(JsonElement el) {
        if (el == null || el.isJsonNull()) return "";
        if (el.isJsonPrimitive()) {
            return stripLegacyFormatting(el.getAsString());
        }
        if (el.isJsonObject()) {
            JsonObject obj = el.getAsJsonObject();
            StringBuilder sb = new StringBuilder();
            if (obj.has("text") && obj.get("text").isJsonPrimitive()) {
                sb.append(stripLegacyFormatting(obj.get("text").getAsString()));
            }
            if (obj.has("extra") && obj.get("extra").isJsonArray()) {
                for (JsonElement child : obj.getAsJsonArray("extra")) {
                    sb.append(flattenText(child));
                }
            }
            return sb.toString();
        }
        if (el.isJsonArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonElement child : el.getAsJsonArray()) {
                sb.append(flattenText(child));
            }
            return sb.toString();
        }
        return "";
    }

    private static String stripLegacyFormatting(String s) {
        return s.replaceAll("§[0-9a-fk-orA-FK-OR]", "");
    }

    private static void sendPacket(OutputStream out, byte[] body) throws IOException {
        ByteArrayOutputStream frame = new ByteArrayOutputStream(body.length + 5);
        writeVarInt(frame, body.length);
        frame.write(body);
        out.write(frame.toByteArray());
        out.flush();
    }

    static void writeString(OutputStream out, String s) throws IOException {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        writeVarInt(out, bytes.length);
        out.write(bytes);
    }

    public static void writeVarInt(OutputStream out, int value) throws IOException {
        int v = value;
        while ((v & ~0x7F) != 0) {
            out.write((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.write(v);
    }

    public static int readVarInt(InputStream in) throws IOException {
        int numRead = 0;
        int result = 0;
        int read;
        do {
            read = in.read();
            if (read < 0) {
                throw new IOException("Unexpected EOF reading VarInt");
            }
            int value = read & 0x7F;
            result |= value << (7 * numRead);
            numRead++;
            if (numRead > 5) {
                throw new IOException("VarInt too big");
            }
        } while ((read & 0x80) != 0);
        return result;
    }
}

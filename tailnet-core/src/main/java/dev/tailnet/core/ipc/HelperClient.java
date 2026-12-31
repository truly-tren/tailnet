// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.core.ipc;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.tailnet.core.ipc.TailnetStatus.NodeState;
import dev.tailnet.core.ipc.TailnetStatus.PeerInfo;
import dev.tailnet.core.ipc.TailnetStatus.Snapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Manages the tailnet-helper Go sidecar lifecycle and line-delimited JSON control channel.
 */
public final class HelperClient implements Closeable {
    private static final Logger LOG = LoggerFactory.getLogger("tailnet");

    public interface EventListener {
        void onState(NodeState state, String authUrl, boolean expired);
        void onAuthUrl(String authUrl);
        void onError(String message);
        void onExit();
    }

    private final Process process;
    private final int port;
    private final String token;
    private final Socket controlSocket;
    private final BufferedWriter controlOut;
    private final Object writeLock = new Object();
    private final AtomicLong seq = new AtomicLong(1);
    private final Map<Long, CompletableFuture<JsonObject>> pending = new ConcurrentHashMap<>();
    private final EventListener listener;
    private volatile boolean closed;

    private HelperClient(Process process, int port, String token, Socket controlSocket, EventListener listener) throws IOException {
        this.process = process;
        this.port = port;
        this.token = token;
        this.controlSocket = controlSocket;
        this.listener = listener;
        this.controlOut = new BufferedWriter(new OutputStreamWriter(controlSocket.getOutputStream(), StandardCharsets.UTF_8));

        JsonObject hello = new JsonObject();
        hello.addProperty("token", token);
        hello.addProperty("op", "control");
        synchronized (writeLock) {
            controlOut.write(hello.toString());
            controlOut.newLine();
            controlOut.flush();
        }

        BufferedReader controlIn = new BufferedReader(new InputStreamReader(controlSocket.getInputStream(), StandardCharsets.UTF_8));
        Thread readerThread = new Thread(() -> readLoop(controlIn), "tailnet-helper-ctrl");
        readerThread.setDaemon(true);
        readerThread.start();

        Thread stderrThread = new Thread(this::drainStderr, "tailnet-helper-stderr");
        stderrThread.setDaemon(true);
        stderrThread.start();
    }

    public static HelperClient spawn(Path helperBinary, EventListener listener) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(helperBinary.toAbsolutePath().toString());
        pb.redirectErrorStream(false);
        Process proc = pb.start();

        BufferedReader stdout = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));
        String readyLine = stdout.readLine();
        if (readyLine == null || !readyLine.startsWith("READY ")) {
            proc.destroyForcibly();
            throw new IOException("tailnet-helper failed to start (unexpected stdout: " + readyLine + ")");
        }
        String[] parts = readyLine.trim().split("\\s+");
        if (parts.length != 3) {
            proc.destroyForcibly();
            throw new IOException("tailnet-helper emitted malformed READY line");
        }
        int port;
        try {
            port = Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            proc.destroyForcibly();
            throw new IOException("tailnet-helper emitted invalid port", e);
        }
        String token = parts[2];

        Socket ctrl = new Socket();
        ctrl.setTcpNoDelay(true);
        ctrl.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 5_000);
        return new HelperClient(proc, port, token, ctrl, listener);
    }

    public TunnelDialer dialer() {
        return new TunnelDialer(port, token);
    }

    public Snapshot startNode(Path stateDir, String hostname, String controlUrl, String authKey) throws IOException {
        JsonObject req = new JsonObject();
        req.addProperty("op", "start");
        req.addProperty("stateDir", stateDir.toAbsolutePath().toString());
        req.addProperty("hostname", hostname);
        if (controlUrl != null && !controlUrl.isBlank()) {
            req.addProperty("controlUrl", controlUrl.trim());
        }
        if (authKey != null && !authKey.isBlank()) {
            req.addProperty("authKey", authKey.trim());
        }
        JsonObject reply = sendCommand(req, 25_000);
        return parseStatus(reply);
    }

    public String loginInteractive() throws IOException {
        JsonObject req = new JsonObject();
        req.addProperty("op", "login_interactive");
        JsonObject reply = sendCommand(req, 20_000);
        return reply.has("authUrl") ? reply.get("authUrl").getAsString() : "";
    }

    public void loginAuthKey(String authKey) throws IOException {
        JsonObject req = new JsonObject();
        req.addProperty("op", "login_authkey");
        req.addProperty("authKey", authKey.trim());
        sendCommand(req, 20_000);
    }

    public void logout() throws IOException {
        JsonObject req = new JsonObject();
        req.addProperty("op", "logout");
        sendCommand(req, 12_000);
    }

    public void exposeTcp(int listenPort, String targetAddr) throws IOException {
        JsonObject req = new JsonObject();
        req.addProperty("op", "expose_tcp");
        req.addProperty("listenPort", listenPort);
        req.addProperty("targetAddr", targetAddr);
        sendCommand(req, 12_000);
    }

    public void unexposeTcp(int listenPort) throws IOException {
        JsonObject req = new JsonObject();
        req.addProperty("op", "unexpose_tcp");
        req.addProperty("listenPort", listenPort);
        sendCommand(req, 8_000);
    }

    public Snapshot fetchStatus() throws IOException {
        JsonObject req = new JsonObject();
        req.addProperty("op", "status");
        JsonObject reply = sendCommand(req, 8_000);
        return parseStatus(reply);
    }

    private JsonObject sendCommand(JsonObject req, long timeoutMs) throws IOException {
        if (closed) {
            throw new IOException("HelperClient is closed");
        }
        long id = seq.getAndIncrement();
        req.addProperty("id", id);
        CompletableFuture<JsonObject> future = new CompletableFuture<>();
        pending.put(id, future);
        try {
            synchronized (writeLock) {
                controlOut.write(req.toString());
                controlOut.newLine();
                controlOut.flush();
            }
            JsonObject reply = future.get(timeoutMs, TimeUnit.MILLISECONDS);
            boolean ok = reply.has("ok") && reply.get("ok").getAsBoolean();
            if (!ok) {
                String err = reply.has("error") ? reply.get("error").getAsString() : "unknown error";
                throw new IOException(err);
            }
            return reply;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Helper command '" + req.get("op").getAsString() + "' failed", e);
        } finally {
            pending.remove(id);
        }
    }

    private void readLoop(BufferedReader in) {
        try {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.isBlank()) continue;
                JsonObject obj = JsonParser.parseString(line).getAsJsonObject();
                String type = obj.has("type") ? obj.get("type").getAsString() : "";
                if ("reply".equals(type) && obj.has("id")) {
                    long id = obj.get("id").getAsLong();
                    CompletableFuture<JsonObject> f = pending.remove(id);
                    if (f != null) {
                        f.complete(obj);
                    }
                } else if ("event".equals(type)) {
                    dispatchEvent(obj);
                }
            }
        } catch (Exception e) {
            if (!closed) {
                LOG.debug("Helper control stream ended: {}", e.getMessage());
            }
        } finally {
            failAllPending(new IOException("Helper control connection closed"));
            if (!closed && listener != null) {
                listener.onExit();
            }
        }
    }

    private void dispatchEvent(JsonObject obj) {
        if (listener == null) return;
        String event = obj.has("event") ? obj.get("event").getAsString() : "";
        switch (event) {
            case "state" -> {
                String backend = getStr(obj, "state");
                String authUrl = getStr(obj, "authUrl");
                boolean expired = obj.has("expired") && obj.get("expired").getAsBoolean();
                listener.onState(NodeState.fromBackend(backend, expired), authUrl, expired);
            }
            case "auth_url" -> listener.onAuthUrl(getStr(obj, "authUrl"));
            case "error" -> listener.onError(getStr(obj, "error"));
            default -> {
            }
        }
    }

    private void drainStderr() {
        try (BufferedReader err = new BufferedReader(new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = err.readLine()) != null) {
                LOG.warn("[tailnet-helper] {}", line);
            }
        } catch (IOException ignored) {
        }
    }

    private void failAllPending(IOException cause) {
        for (CompletableFuture<JsonObject> f : pending.values()) {
            f.completeExceptionally(cause);
        }
        pending.clear();
    }

    private static Snapshot parseStatus(JsonObject reply) {
        if (!reply.has("status") || reply.get("status").isJsonNull()) {
            return Snapshot.disconnected();
        }
        JsonObject st = reply.getAsJsonObject("status");
        String backend = getStr(st, "backendState");
        String authUrl = getStr(st, "authUrl");
        boolean expired = st.has("expired") && st.get("expired").getAsBoolean();
        PeerInfo self = st.has("self") && st.get("self").isJsonObject()
                ? parsePeer(st.getAsJsonObject("self")) : null;
        List<PeerInfo> peers = new ArrayList<>();
        if (st.has("peers") && st.get("peers").isJsonArray()) {
            for (JsonElement el : st.getAsJsonArray("peers")) {
                if (el.isJsonObject()) {
                    peers.add(parsePeer(el.getAsJsonObject()));
                }
            }
        }
        return new Snapshot(NodeState.fromBackend(backend, expired), backend, authUrl, expired, "", self, peers);
    }

    private static PeerInfo parsePeer(JsonObject p) {
        List<String> ips = new ArrayList<>();
        if (p.has("ips") && p.get("ips").isJsonArray()) {
            JsonArray arr = p.getAsJsonArray("ips");
            for (JsonElement el : arr) {
                if (el.isJsonPrimitive()) ips.add(el.getAsString());
            }
        }
        List<Integer> allowedPorts = new ArrayList<>();
        if (p.has("allowedTcpPorts") && p.get("allowedTcpPorts").isJsonArray()) {
            for (JsonElement el : p.getAsJsonArray("allowedTcpPorts")) {
                if (el.isJsonPrimitive()) {
                    try {
                        allowedPorts.add(el.getAsInt());
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        long keyExpiry = p.has("keyExpiryEpochSec") && p.get("keyExpiryEpochSec").isJsonPrimitive()
                ? p.get("keyExpiryEpochSec").getAsLong() : 0L;
        boolean allPorts = !p.has("allPortsAllowed") || p.get("allPortsAllowed").getAsBoolean();
        return new PeerInfo(
                getStr(p, "id"),
                getStr(p, "hostName"),
                getStr(p, "dnsName"),
                ips,
                p.has("online") && p.get("online").getAsBoolean(),
                p.has("direct") && p.get("direct").getAsBoolean(),
                getStr(p, "curAddr"),
                getStr(p, "relay"),
                getStr(p, "os"),
                p.has("expired") && p.get("expired").getAsBoolean(),
                keyExpiry,
                allPorts,
                allowedPorts
        );
    }

    private static String getStr(JsonObject obj, String key) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : "";
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        try {
            JsonObject stop = new JsonObject();
            stop.addProperty("op", "stop");
            stop.addProperty("id", seq.getAndIncrement());
            synchronized (writeLock) {
                controlOut.write(stop.toString());
                controlOut.newLine();
                controlOut.flush();
            }
        } catch (IOException ignored) {
        }
        try {
            controlSocket.close();
        } catch (IOException ignored) {
        }
        failAllPending(new IOException("HelperClient closed"));
        try {
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
    }
}

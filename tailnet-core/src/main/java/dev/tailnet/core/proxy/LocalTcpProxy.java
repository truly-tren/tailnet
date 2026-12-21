// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.core.proxy;

import dev.tailnet.core.ipc.TunnelDialer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Binds an ephemeral 127.0.0.1 TCP port for Minecraft's client connection and
 * pumps bytes bidirectionally over a Tailnet TCP tunnel off the render/tick thread.
 */
public final class LocalTcpProxy implements Closeable {
    private static final Logger LOG = LoggerFactory.getLogger("tailnet");
    private static final int COPY_BUFFER_BYTES = 32 * 1024;
    private static final AtomicInteger THREAD_SEQ = new AtomicInteger(1);

    private final ServerSocket serverSocket;
    private final TunnelDialer dialer;
    private final String remoteHost;
    private final int remotePort;
    private final ExecutorService executor;
    private final Set<Socket> activeSockets = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    public LocalTcpProxy(TunnelDialer dialer, String remoteHost, int remotePort) throws IOException {
        this.dialer = dialer;
        this.remoteHost = remoteHost;
        this.remotePort = remotePort;
        this.serverSocket = new ServerSocket();
        this.serverSocket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 8);
        this.executor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "tailnet-tcp-" + THREAD_SEQ.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
        this.executor.execute(this::acceptLoop);
    }

    public int localPort() {
        return serverSocket.getLocalPort();
    }

    public String remoteHost() {
        return remoteHost;
    }

    public int remotePort() {
        return remotePort;
    }

    private void acceptLoop() {
        while (!closed) {
            Socket client;
            try {
                client = serverSocket.accept();
                client.setTcpNoDelay(true);
            } catch (IOException e) {
                if (!closed) {
                    LOG.debug("LocalTcpProxy accept stopped: {}", e.getMessage());
                }
                break;
            }
            activeSockets.add(client);
            executor.execute(() -> bridge(client));
        }
    }

    private void bridge(Socket client) {
        Socket remote = null;
        try {
            remote = dialer.openTcp(remoteHost, remotePort);
            activeSockets.add(remote);

            Socket finalRemote = remote;
            executor.execute(() -> pump(finalRemote, client));
            pump(client, remote);
        } catch (IOException e) {
            if (!closed) {
                LOG.warn("Tailnet TCP bridge to {}:{} failed: {}", remoteHost, remotePort, e.getMessage());
            }
        } finally {
            closeQuietly(client);
            closeQuietly(remote);
        }
    }

    private void pump(Socket src, Socket dst) {
        byte[] buf = new byte[COPY_BUFFER_BYTES];
        try {
            InputStream in = src.getInputStream();
            OutputStream out = dst.getOutputStream();
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) {
                    out.write(buf, 0, n);
                    out.flush();
                }
            }
            try {
                dst.shutdownOutput();
            } catch (IOException ignored) {
            }
        } catch (IOException ignored) {
            // Normal on disconnect or close.
        }
    }

    private void closeQuietly(Socket s) {
        if (s == null) return;
        activeSockets.remove(s);
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        try {
            serverSocket.close();
        } catch (IOException ignored) {
        }
        for (Socket s : activeSockets) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
        activeSockets.clear();
        executor.shutdownNow();
    }
}

// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.compat;

import de.maxhenkel.voicechat.api.ClientVoicechatSocket;
import de.maxhenkel.voicechat.api.RawUdpPacket;
import dev.tailnet.core.proxy.ActiveTunnelSession;
import dev.tailnet.core.proxy.UdpRelaySession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;

/**
 * ClientVoicechatSocket that dynamically routes UDP over tsnet when connected
 * through Tailnet, and delegates untouched to Simple Voice Chat's default socket
 * for vanilla/public servers.
 */
public final class TailnetVoicechatSocket implements ClientVoicechatSocket {
    private static final Logger LOG = LoggerFactory.getLogger("tailnet");
    private static final int QUEUE_CAPACITY = 256;
    private static final RawUdpPacket POISON = new SimpleRawPacket(new byte[0], null, 0L);

    private final ClientVoicechatSocket fallback;
    private final BlockingQueue<RawUdpPacket> incoming = new ArrayBlockingQueue<>(QUEUE_CAPACITY);

    private volatile boolean closed = true;
    private volatile boolean tailnetMode;
    private volatile ActiveTunnelSession.Session activeSession;
    private volatile UdpRelaySession relay;
    private volatile SocketAddress lastVoiceAddress;
    private volatile Thread readerThread;

    // Fallback plain DatagramSocket used only if SVC did not provide a default socket.
    private volatile DatagramSocket plainFallback;

    public TailnetVoicechatSocket(ClientVoicechatSocket fallback) {
        this.fallback = fallback;
    }

    @Override
    public void open() throws Exception {
        closed = false;
        incoming.clear();
        ActiveTunnelSession.Session session = ActiveTunnelSession.current();
        if (session != null) {
            this.tailnetMode = true;
            this.activeSession = session;
            LOG.info("VoiceChat socket opened in dynamic Tailnet mode for {}", session.remoteHost());
        } else {
            this.tailnetMode = false;
            this.activeSession = null;
            if (fallback != null) {
                fallback.open();
            } else {
                plainFallback = new DatagramSocket();
            }
        }
    }

    @Override
    public RawUdpPacket read() throws Exception {
        if (!tailnetMode) {
            if (fallback != null) {
                return fallback.read();
            }
            DatagramSocket ds = plainFallback;
            if (ds == null || ds.isClosed()) {
                throw new IOException("Voice socket closed");
            }
            byte[] buf = new byte[4096];
            DatagramPacket pkt = new DatagramPacket(buf, buf.length);
            ds.receive(pkt);
            byte[] copy = new byte[pkt.getLength()];
            System.arraycopy(buf, 0, copy, 0, pkt.getLength());
            return new SimpleRawPacket(copy, pkt.getSocketAddress(), System.currentTimeMillis());
        }

        RawUdpPacket pkt = incoming.take();
        if (pkt == POISON || closed) {
            throw new IOException("Tailnet voice socket closed");
        }
        return pkt;
    }

    @Override
    public void send(byte[] data, SocketAddress address) throws Exception {
        if (closed) {
            throw new IOException("Voice socket closed");
        }
        if (!tailnetMode) {
            if (fallback != null) {
                fallback.send(data, address);
                return;
            }
            DatagramSocket ds = plainFallback;
            if (ds != null && !ds.isClosed()) {
                ds.send(new DatagramPacket(data, data.length, address));
            }
            return;
        }

        if (!(address instanceof InetSocketAddress isa)) {
            throw new IOException("Unsupported voice address: " + address);
        }
        ActiveTunnelSession.Session session = activeSession;
        if (session == null) {
            throw new IOException("Tailnet session no longer active");
        }

        // Resolve target host dynamically:
        // - If SVC points at loopback (our local TCP proxy), dial the server's Tailscale host + negotiated port.
        // - Otherwise (custom voice_host like mc.tailnet.ts.net or 100.x.y.z), dial that host + port directly over tsnet.
        String host = resolveVoiceHost(isa, session);
        int port = isa.getPort();
        lastVoiceAddress = address;

        UdpRelaySession current = ensureRelay(session, host, port);
        current.send(data, 0, data.length);
    }

    private synchronized UdpRelaySession ensureRelay(ActiveTunnelSession.Session session, String host, int port)
            throws IOException {
        UdpRelaySession existing = relay;
        if (existing != null && !existing.isClosed()
                && existing.remoteHost().equalsIgnoreCase(host)
                && existing.remotePort() == port) {
            return existing;
        }
        if (existing != null) {
            existing.close();
        }

        UdpRelaySession created = new UdpRelaySession(session.dialer(), host, port);
        relay = created;

        Thread reader = new Thread(() -> relayReadLoop(created), "tailnet-voice-rx");
        reader.setDaemon(true);
        readerThread = reader;
        reader.start();
        LOG.info("VoiceChat UDP tunnel active -> {}:{}", host, port);
        return created;
    }

    private void relayReadLoop(UdpRelaySession r) {
        try {
            while (!closed && !r.isClosed()) {
                byte[] payload = r.receive();
                if (payload == null) {
                    break;
                }
                RawUdpPacket packet = new SimpleRawPacket(payload, lastVoiceAddress, System.currentTimeMillis());
                if (!incoming.offer(packet)) {
                    // Drop oldest datagram to preserve real-time voice latency under load.
                    incoming.poll();
                    incoming.offer(packet);
                }
            }
        } catch (IOException ignored) {
            // Expected on disconnect/close.
        }
    }

    private static String resolveVoiceHost(InetSocketAddress isa, ActiveTunnelSession.Session session) {
        String rawHost = isa.getHostString();
        if (rawHost == null || rawHost.isBlank()
                || "127.0.0.1".equals(rawHost)
                || "localhost".equalsIgnoreCase(rawHost)
                || "::1".equals(rawHost)
                || "0.0.0.0".equals(rawHost)) {
            return session.remoteHost();
        }
        return rawHost;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;

        UdpRelaySession r = relay;
        relay = null;
        if (r != null) {
            r.close();
        }
        Thread rt = readerThread;
        readerThread = null;
        if (rt != null) {
            rt.interrupt();
        }
        incoming.clear();
        incoming.offer(POISON);

        if (fallback != null && !tailnetMode) {
            fallback.close();
        }
        DatagramSocket ds = plainFallback;
        plainFallback = null;
        if (ds != null) {
            ds.close();
        }
    }

    @Override
    public boolean isClosed() {
        if (!tailnetMode && fallback != null) {
            return fallback.isClosed();
        }
        return closed;
    }

    private record SimpleRawPacket(byte[] data, SocketAddress address, long timestamp) implements RawUdpPacket {
        @Override
        public byte[] getData() {
            return data;
        }

        @Override
        public SocketAddress getSocketAddress() {
            return address;
        }

        @Override
        public long getTimestamp() {
            return timestamp;
        }
    }
}

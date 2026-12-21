// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.core.proxy;

import dev.tailnet.core.ipc.TunnelDialer;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;

/**
 * Framed UDP datagram relay over the loopback socket to tailnet-helper.
 * Wire format: [2-byte big-endian length][payload bytes].
 * Reuses a pre-allocated send frame buffer to minimize GC pressure during voice chat.
 */
public final class UdpRelaySession implements Closeable {
    public static final int MAX_DATAGRAM_BYTES = 65535;

    private final Socket socket;
    private final DataInputStream in;
    private final DataOutputStream out;
    private final byte[] sendFrame = new byte[2 + MAX_DATAGRAM_BYTES];
    private final Object sendLock = new Object();
    private final String remoteHost;
    private final int remotePort;
    private volatile boolean closed;

    public UdpRelaySession(TunnelDialer dialer, String remoteHost, int remotePort) throws IOException {
        this.remoteHost = remoteHost;
        this.remotePort = remotePort;
        this.socket = dialer.openUdp(remoteHost, remotePort);
        this.in = new DataInputStream(socket.getInputStream());
        this.out = new DataOutputStream(socket.getOutputStream());
    }

    public String remoteHost() {
        return remoteHost;
    }

    public int remotePort() {
        return remotePort;
    }

    public void send(byte[] data, int offset, int length) throws IOException {
        if (closed) {
            throw new IOException("UDP relay session closed");
        }
        if (length <= 0 || length > MAX_DATAGRAM_BYTES) {
            return;
        }
        synchronized (sendLock) {
            sendFrame[0] = (byte) ((length >>> 8) & 0xFF);
            sendFrame[1] = (byte) (length & 0xFF);
            System.arraycopy(data, offset, sendFrame, 2, length);
            out.write(sendFrame, 0, 2 + length);
            out.flush();
        }
    }

    public byte[] receive() throws IOException {
        if (closed) {
            return null;
        }
        int len = in.readUnsignedShort();
        if (len <= 0 || len > MAX_DATAGRAM_BYTES) {
            throw new IOException("Invalid UDP relay frame length: " + len);
        }
        byte[] payload = new byte[len];
        in.readFully(payload);
        return payload;
    }

    public boolean isClosed() {
        return closed || socket.isClosed();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }
}

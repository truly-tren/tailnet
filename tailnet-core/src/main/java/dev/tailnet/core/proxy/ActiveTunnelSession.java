// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.core.proxy;

import dev.tailnet.core.ipc.TunnelDialer;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Tracks the currently active Tailnet game session so optional integrations
 * (like Simple Voice Chat's ClientVoicechatSocket) can dynamically route UDP
 * to the right Tailscale peer without extra local port configuration.
 */
public final class ActiveTunnelSession {
    public record Session(
            String profileId,
            String nodeId,
            String remoteHost,
            int remotePort,
            LocalTcpProxy tcpProxy,
            TunnelDialer dialer
    ) {
        public void closeProxy() {
            tcpProxy.close();
        }
    }

    private static final AtomicReference<Session> CURRENT = new AtomicReference<>();

    private ActiveTunnelSession() {
    }

    public static Session current() {
        return CURRENT.get();
    }

    public static void set(Session next) {
        Session prev = CURRENT.getAndSet(next);
        if (prev != null && prev != next) {
            prev.closeProxy();
        }
    }

    public static void clear() {
        Session prev = CURRENT.getAndSet(null);
        if (prev != null) {
            prev.closeProxy();
        }
    }
}

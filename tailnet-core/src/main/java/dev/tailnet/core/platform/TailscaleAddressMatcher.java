// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.core.platform;

import dev.tailnet.core.ipc.TailnetStatus.PeerInfo;

import java.util.List;
import java.util.Locale;

/**
 * Identifies whether a hostname or IP belongs to a Tailscale network
 * (CGNAT 100.64.0.0/10, Tailscale IPv6 ULA fd7a:115c:a1e0::/48, *.ts.net,
 * or any known peer IP/DNS/hostname).
 */
public final class TailscaleAddressMatcher {
    private TailscaleAddressMatcher() {
    }

    public static boolean isTailscaleHost(String rawHost, List<PeerInfo> peers) {
        if (rawHost == null || rawHost.isBlank()) {
            return false;
        }
        String host = rawHost.trim().toLowerCase(Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        if (host.equals("127.0.0.1") || host.equals("localhost") || host.equals("::1")) {
            return false;
        }
        if (isTailscaleIpv4(host) || host.startsWith("fd7a:115c:a1e0:")) {
            return true;
        }
        if (host.endsWith(".ts.net") || host.endsWith(".ts.net.")) {
            return true;
        }
        if (peers != null) {
            String stripped = host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
            for (PeerInfo p : peers) {
                if (p == null) continue;
                if (p.ips() != null) {
                    for (String ip : p.ips()) {
                        if (ip != null && ip.equalsIgnoreCase(stripped)) {
                            return true;
                        }
                    }
                }
                String dns = p.dnsName() == null ? "" : p.dnsName().toLowerCase(Locale.ROOT);
                if (dns.endsWith(".")) dns = dns.substring(0, dns.length() - 1);
                if (!dns.isEmpty() && dns.equals(stripped)) {
                    return true;
                }
                if (p.hostName() != null && !p.hostName().isBlank()
                        && p.hostName().equalsIgnoreCase(stripped)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean isTailscaleIpv4(String host) {
        String[] parts = host.split("\\.");
        if (parts.length != 4) {
            return false;
        }
        try {
            int a = Integer.parseInt(parts[0]);
            int b = Integer.parseInt(parts[1]);
            int c = Integer.parseInt(parts[2]);
            int d = Integer.parseInt(parts[3]);
            if (a != 100 || b < 64 || b > 127) {
                return false;
            }
            return c >= 0 && c <= 255 && d >= 0 && d <= 255;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}

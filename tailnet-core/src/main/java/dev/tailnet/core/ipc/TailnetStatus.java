// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.core.ipc;

import java.util.List;

/**
 * Immutable status records mirroring tailnet-helper JSON responses.
 */
public final class TailnetStatus {
    private TailnetStatus() {
    }

    public enum NodeState {
        DISCONNECTED,
        STARTING,
        NEEDS_LOGIN,
        EXPIRED,
        NEEDS_MACHINE_AUTH,
        RUNNING,
        STOPPED,
        LOCKED,
        ERROR;

        public static NodeState fromBackend(String backendState, boolean expired) {
            if (backendState == null) {
                return DISCONNECTED;
            }
            return switch (backendState) {
                case "Running" -> RUNNING;
                case "Starting", "NoState" -> STARTING;
                case "NeedsLogin" -> expired ? EXPIRED : NEEDS_LOGIN;
                case "NeedsMachineAuth" -> NEEDS_MACHINE_AUTH;
                case "Stopped" -> STOPPED;
                default -> DISCONNECTED;
            };
        }
    }

    public record PeerInfo(
            String id,
            String hostName,
            String dnsName,
            List<String> ips,
            boolean online,
            boolean direct,
            String curAddr,
            String relay,
            String os,
            boolean expired
    ) {
        public String preferredAddress() {
            if (ips != null) {
                for (String ip : ips) {
                    if (ip != null && ip.contains(".")) {
                        return ip;
                    }
                }
                if (!ips.isEmpty() && ips.get(0) != null && !ips.get(0).isBlank()) {
                    return ips.get(0);
                }
            }
            return dnsName != null && !dnsName.isBlank() ? dnsName : hostName;
        }

        public String displayName() {
            if (hostName != null && !hostName.isBlank()) {
                return hostName;
            }
            if (dnsName != null && !dnsName.isBlank()) {
                int dot = dnsName.indexOf('.');
                return dot > 0 ? dnsName.substring(0, dot) : dnsName;
            }
            return preferredAddress();
        }
    }

    public record Snapshot(
            NodeState state,
            String backendState,
            String authUrl,
            boolean expired,
            String errorMessage,
            PeerInfo self,
            List<PeerInfo> peers
    ) {
        public static Snapshot disconnected() {
            return new Snapshot(NodeState.DISCONNECTED, "Stopped", "", false, "", null, List.of());
        }

        public static Snapshot locked(String msg) {
            return new Snapshot(NodeState.LOCKED, "Locked", "", false, msg, null, List.of());
        }

        public static Snapshot error(String msg) {
            return new Snapshot(NodeState.ERROR, "Error", "", false, msg, null, List.of());
        }

        public boolean isRunning() {
            return state == NodeState.RUNNING;
        }

        public boolean needsAuth() {
            return state == NodeState.NEEDS_LOGIN || state == NodeState.EXPIRED;
        }
    }
}

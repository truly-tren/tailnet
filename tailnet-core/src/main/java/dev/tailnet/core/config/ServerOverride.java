// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.core.config;

import java.util.Objects;

/**
 * Per-(profile, nodeId, port) local overrides mimicking vanilla ServerData editing
 * (display name and resource pack policy). MOTD and server icon always come live from ping.
 */
public final class ServerOverride {
    public enum PackPolicy {
        PROMPT,
        ENABLED,
        DISABLED;

        public static PackPolicy fromString(String raw) {
            if (raw == null || raw.isBlank()) {
                return PROMPT;
            }
            return switch (raw.trim().toUpperCase()) {
                case "ENABLED" -> ENABLED;
                case "DISABLED" -> DISABLED;
                default -> PROMPT;
            };
        }
    }

    private String profileId;
    private String nodeId;
    private int port;
    private String customName;
    private String packPolicy;

    public ServerOverride() {
        this.profileId = "";
        this.nodeId = "";
        this.port = SavedDevice.DEFAULT_PORT;
        this.customName = "";
        this.packPolicy = PackPolicy.PROMPT.name();
    }

    public ServerOverride(String profileId, String nodeId, int port, String customName, PackPolicy packPolicy) {
        this.profileId = profileId == null ? "" : profileId;
        this.nodeId = nodeId == null ? "" : nodeId;
        this.port = port;
        this.customName = customName == null ? "" : customName.trim();
        this.packPolicy = (packPolicy == null ? PackPolicy.PROMPT : packPolicy).name();
    }

    public String getProfileId() {
        return profileId == null ? "" : profileId;
    }

    public String getNodeId() {
        return nodeId == null ? "" : nodeId;
    }

    public int getPort() {
        return port;
    }

    public String getCustomName() {
        return customName == null ? "" : customName.trim();
    }

    public void setCustomName(String customName) {
        this.customName = customName == null ? "" : customName.trim();
    }

    public PackPolicy getPackPolicy() {
        return PackPolicy.fromString(packPolicy);
    }

    public void setPackPolicy(PackPolicy policy) {
        this.packPolicy = (policy == null ? PackPolicy.PROMPT : policy).name();
    }

    public boolean matches(String profileId, String nodeId, int port) {
        return Objects.equals(getProfileId(), profileId)
                && Objects.equals(getNodeId(), nodeId)
                && this.port == port;
    }
}

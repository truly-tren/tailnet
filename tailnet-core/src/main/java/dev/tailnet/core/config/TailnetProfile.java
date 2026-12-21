// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.core.config;

import java.util.Objects;
import java.util.UUID;

/**
 * Represents a single Tailscale or Headscale account/tailnet profile.
 * Only one profile is active at a time.
 */
public final class TailnetProfile {
    private String id;
    private String label;
    private String hostname;
    private String controlUrl;
    private String authKey;
    private boolean autoReconnect;

    public TailnetProfile() {
        this.id = UUID.randomUUID().toString();
        this.label = "Default";
        this.hostname = "minecraft-tailnet";
        this.controlUrl = "";
        this.authKey = "";
        this.autoReconnect = true;
    }

    public TailnetProfile(String id, String label, String hostname, String controlUrl, String authKey, boolean autoReconnect) {
        this.id = (id == null || id.isBlank()) ? UUID.randomUUID().toString() : id;
        this.label = (label == null || label.isBlank()) ? "Default" : label.trim();
        this.hostname = sanitizeHostname(hostname);
        this.controlUrl = (controlUrl == null) ? "" : controlUrl.trim();
        this.authKey = (authKey == null) ? "" : authKey.trim();
        this.autoReconnect = autoReconnect;
    }

    public static String sanitizeHostname(String raw) {
        if (raw == null || raw.isBlank()) {
            return "minecraft-tailnet";
        }
        String lower = raw.trim().toLowerCase().replaceAll("[^a-z0-9-]", "-");
        lower = lower.replaceAll("-{2,}", "-").replaceAll("^-+|-+$", "");
        if (lower.isEmpty()) {
            return "minecraft-tailnet";
        }
        return lower.length() > 63 ? lower.substring(0, 63).replaceAll("-+$", "") : lower;
    }

    public String getId() {
        return id;
    }

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = (label == null || label.isBlank()) ? "Profile" : label.trim();
    }

    public String getHostname() {
        return hostname;
    }

    public void setHostname(String hostname) {
        this.hostname = sanitizeHostname(hostname);
    }

    public String getControlUrl() {
        return controlUrl == null ? "" : controlUrl;
    }

    public void setControlUrl(String controlUrl) {
        this.controlUrl = controlUrl == null ? "" : controlUrl.trim();
    }

    public String getAuthKey() {
        return authKey == null ? "" : authKey;
    }

    public void setAuthKey(String authKey) {
        this.authKey = authKey == null ? "" : authKey.trim();
    }

    public boolean hasAuthKey() {
        return authKey != null && !authKey.isBlank();
    }

    public boolean isAutoReconnect() {
        return autoReconnect;
    }

    public void setAutoReconnect(boolean autoReconnect) {
        this.autoReconnect = autoReconnect;
    }

    public TailnetProfile copy() {
        return new TailnetProfile(id, label, hostname, controlUrl, authKey, autoReconnect);
    }

    @Override
    public String toString() {
        // Never include authKey in toString/logs.
        return "TailnetProfile{id='" + id + "', label='" + label + "', hostname='" + hostname +
                "', controlUrl='" + controlUrl + "', hasAuthKey=" + hasAuthKey() +
                ", autoReconnect=" + autoReconnect + '}';
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof TailnetProfile other)) return false;
        return Objects.equals(id, other.id);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id);
    }
}

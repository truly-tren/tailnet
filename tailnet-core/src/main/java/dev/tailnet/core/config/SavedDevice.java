// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.core.config;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Per-(profile, device) saved server port configuration.
 * Default port 25565 is shown for live peers automatically; extra user-supplied
 * ports persist locally per device across restarts.
 */
public final class SavedDevice {
    public static final int DEFAULT_PORT = 25565;

    private String profileId;
    private String nodeId;
    private String label;
    private String host;
    private List<Integer> ports;

    public SavedDevice() {
        this.ports = new ArrayList<>();
    }

    public SavedDevice(String profileId, String nodeId, String label, String host, List<Integer> ports) {
        this.profileId = profileId == null ? "" : profileId;
        this.nodeId = nodeId == null ? "" : nodeId;
        this.label = (label == null || label.isBlank()) ? (host == null ? nodeId : host) : label.trim();
        this.host = host == null ? "" : host.trim();
        Set<Integer> dedup = new LinkedHashSet<>();
        if (ports != null) {
            for (Integer p : ports) {
                if (isValidPort(p)) {
                    dedup.add(p);
                }
            }
        }
        if (dedup.isEmpty()) {
            dedup.add(DEFAULT_PORT);
        }
        this.ports = new ArrayList<>(dedup);
    }

    public static boolean isValidPort(Integer port) {
        return port != null && port >= 1 && port <= 65535;
    }

    public String getProfileId() {
        return profileId == null ? "" : profileId;
    }

    public String getNodeId() {
        return nodeId == null ? "" : nodeId;
    }

    public String getLabel() {
        return label == null || label.isBlank() ? getHost() : label;
    }

    public void setLabel(String label) {
        if (label != null && !label.isBlank()) {
            this.label = label.trim();
        }
    }

    public String getHost() {
        return host == null ? "" : host;
    }

    public void setHost(String host) {
        if (host != null && !host.isBlank()) {
            this.host = host.trim();
        }
    }

    public List<Integer> getPorts() {
        if (ports == null || ports.isEmpty()) {
            return List.of(DEFAULT_PORT);
        }
        return Collections.unmodifiableList(ports);
    }

    public boolean addPort(int port) {
        if (!isValidPort(port)) {
            return false;
        }
        if (ports == null) {
            ports = new ArrayList<>();
        }
        if (ports.contains(port)) {
            return false;
        }
        ports.add(port);
        Collections.sort(ports);
        return true;
    }

    public boolean removePort(int port) {
        if (ports == null) {
            return false;
        }
        return ports.remove(Integer.valueOf(port));
    }

    public SavedDevice copy() {
        return new SavedDevice(profileId, nodeId, label, host, ports);
    }
}

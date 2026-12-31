// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.core.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Root persisted JSON configuration stored inside the shared OS Tailnet directory.
 */
public final class TailnetConfig {
    private int schemaVersion = 2;
    private String activeProfileId = "";
    private boolean openToLanTailscale = false;
    private List<TailnetProfile> profiles = new ArrayList<>();
    private List<SavedDevice> savedDevices = new ArrayList<>();
    private List<String> hiddenNodes = new ArrayList<>();
    private List<ServerOverride> serverOverrides = new ArrayList<>();

    public TailnetConfig() {
    }

    public void ensureDefaults(String defaultHostname) {
        if (profiles == null) {
            profiles = new ArrayList<>();
        }
        if (savedDevices == null) {
            savedDevices = new ArrayList<>();
        }
        if (hiddenNodes == null) {
            hiddenNodes = new ArrayList<>();
        }
        if (serverOverrides == null) {
            serverOverrides = new ArrayList<>();
        }
        if (profiles.isEmpty()) {
            TailnetProfile initial = new TailnetProfile(
                    null,
                    "Default",
                    defaultHostname,
                    "",
                    "",
                    true
            );
            profiles.add(initial);
            activeProfileId = initial.getId();
        }
        if (findProfile(activeProfileId).isEmpty()) {
            activeProfileId = profiles.get(0).getId();
        }
    }

    public int getSchemaVersion() {
        return schemaVersion;
    }

    public String getActiveProfileId() {
        return activeProfileId == null ? "" : activeProfileId;
    }

    public void setActiveProfileId(String activeProfileId) {
        this.activeProfileId = activeProfileId == null ? "" : activeProfileId;
    }

    public boolean isOpenToLanTailscale() {
        return openToLanTailscale;
    }

    public void setOpenToLanTailscale(boolean openToLanTailscale) {
        this.openToLanTailscale = openToLanTailscale;
    }

    public List<TailnetProfile> getProfiles() {
        return profiles;
    }

    public List<SavedDevice> getSavedDevices() {
        return savedDevices;
    }

    public List<String> getHiddenNodes() {
        return hiddenNodes;
    }

    public List<ServerOverride> getServerOverrides() {
        return serverOverrides;
    }

    public static String hiddenKey(String profileId, String nodeId) {
        return (profileId == null ? "" : profileId) + "|" + (nodeId == null ? "" : nodeId);
    }

    public boolean isNodeHidden(String profileId, String nodeId) {
        return hiddenNodes != null && hiddenNodes.contains(hiddenKey(profileId, nodeId));
    }

    public void setNodeHidden(String profileId, String nodeId, boolean hidden) {
        if (hiddenNodes == null) {
            hiddenNodes = new ArrayList<>();
        }
        String key = hiddenKey(profileId, nodeId);
        if (hidden) {
            if (!hiddenNodes.contains(key)) {
                hiddenNodes.add(key);
            }
        } else {
            hiddenNodes.remove(key);
        }
    }

    public Optional<ServerOverride> findServerOverride(String profileId, String nodeId, int port) {
        if (serverOverrides == null) {
            return Optional.empty();
        }
        for (ServerOverride ov : serverOverrides) {
            if (ov.matches(profileId, nodeId, port)) {
                return Optional.of(ov);
            }
        }
        return Optional.empty();
    }

    public ServerOverride getOrCreateServerOverride(String profileId, String nodeId, int port) {
        Optional<ServerOverride> existing = findServerOverride(profileId, nodeId, port);
        if (existing.isPresent()) {
            return existing.get();
        }
        ServerOverride created = new ServerOverride(profileId, nodeId, port, "", ServerOverride.PackPolicy.PROMPT);
        if (serverOverrides == null) {
            serverOverrides = new ArrayList<>();
        }
        serverOverrides.add(created);
        return created;
    }

    public Optional<TailnetProfile> findProfile(String id) {
        if (id == null || profiles == null) {
            return Optional.empty();
        }
        for (TailnetProfile p : profiles) {
            if (id.equals(p.getId())) {
                return Optional.of(p);
            }
        }
        return Optional.empty();
    }

    public TailnetProfile getActiveProfile() {
        return findProfile(activeProfileId).orElseGet(() -> profiles.get(0));
    }

    public Optional<SavedDevice> findSavedDevice(String profileId, String nodeId) {
        if (savedDevices == null || profileId == null || nodeId == null) {
            return Optional.empty();
        }
        for (SavedDevice d : savedDevices) {
            if (profileId.equals(d.getProfileId()) && nodeId.equals(d.getNodeId())) {
                return Optional.of(d);
            }
        }
        return Optional.empty();
    }

    public SavedDevice getOrCreateSavedDevice(String profileId, String nodeId, String label, String host) {
        Optional<SavedDevice> existing = findSavedDevice(profileId, nodeId);
        if (existing.isPresent()) {
            SavedDevice d = existing.get();
            if (label != null && !label.isBlank()) {
                d.setLabel(label);
            }
            if (host != null && !host.isBlank()) {
                d.setHost(host);
            }
            return d;
        }
        SavedDevice created = new SavedDevice(profileId, nodeId, label, host, List.of(SavedDevice.DEFAULT_PORT));
        savedDevices.add(created);
        return created;
    }
}

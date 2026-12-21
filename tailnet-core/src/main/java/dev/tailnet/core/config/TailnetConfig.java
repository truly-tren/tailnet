// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.core.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Root persisted JSON configuration stored inside the shared OS Tailnet directory.
 */
public final class TailnetConfig {
    private int schemaVersion = 1;
    private String activeProfileId = "";
    private String externalHelperPath = "";
    private List<TailnetProfile> profiles = new ArrayList<>();
    private List<SavedDevice> savedDevices = new ArrayList<>();

    public TailnetConfig() {
    }

    public void ensureDefaults(String defaultHostname) {
        if (profiles == null) {
            profiles = new ArrayList<>();
        }
        if (savedDevices == null) {
            savedDevices = new ArrayList<>();
        }
        if (externalHelperPath == null) {
            externalHelperPath = "";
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

    public String getExternalHelperPath() {
        return externalHelperPath == null ? "" : externalHelperPath.trim();
    }

    public void setExternalHelperPath(String externalHelperPath) {
        this.externalHelperPath = externalHelperPath == null ? "" : externalHelperPath.trim();
    }

    public List<TailnetProfile> getProfiles() {
        return profiles;
    }

    public List<SavedDevice> getSavedDevices() {
        return savedDevices;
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

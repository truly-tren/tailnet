// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.core.platform;

import java.nio.file.Path;
import java.util.Locale;

/**
 * Resolves the shared OS-level Tailnet directory so persistent Tailscale keys
 * and extracted helper binaries are reused across Minecraft versions (26.3 / 26.4.1)
 * and launcher instances.
 */
public final class TailnetPaths {
    private TailnetPaths() {
    }

    public static Path baseDir() {
        String override = System.getProperty("tailnet.home");
        if (override != null && !override.isBlank()) {
            return Path.of(override);
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String userHome = System.getProperty("user.home", ".");
        if (os.contains("win")) {
            String localAppData = System.getenv("LOCALAPPDATA");
            if (localAppData != null && !localAppData.isBlank()) {
                return Path.of(localAppData, "Tailnet");
            }
            return Path.of(userHome, "AppData", "Local", "Tailnet");
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return Path.of(userHome, "Library", "Application Support", "tailnet");
        }
        String xdgData = System.getenv("XDG_DATA_HOME");
        if (xdgData != null && !xdgData.isBlank()) {
            return Path.of(xdgData, "tailnet");
        }
        return Path.of(userHome, ".local", "share", "tailnet");
    }

    public static Path configFile() {
        return baseDir().resolve("config.json");
    }

    public static Path helperCacheDir() {
        return baseDir().resolve("bin");
    }

    public static Path profileDir(String profileId) {
        String safe = profileId == null ? "default" : profileId.replaceAll("[^a-zA-Z0-9._-]", "_");
        return baseDir().resolve("profiles").resolve(safe);
    }

    public static Path profileLockFile(String profileId) {
        return profileDir(profileId).resolve(".tailnet.lock");
    }
}

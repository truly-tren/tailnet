// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.core.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.Set;

/**
 * Atomic JSON reader/writer for {@link TailnetConfig}.
 * Applies owner-only permissions (0600) on POSIX systems because optional
 * auth keys may be stored inside config.json.
 */
public final class ConfigStore {
    private static final Logger LOG = LoggerFactory.getLogger("tailnet");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Set<PosixFilePermission> OWNER_RW =
            EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);

    private final Path configPath;

    public ConfigStore(Path configPath) {
        this.configPath = configPath;
    }

    public Path getConfigPath() {
        return configPath;
    }

    public synchronized TailnetConfig load(String defaultHostname) {
        if (Files.exists(configPath)) {
            try {
                String json = Files.readString(configPath, StandardCharsets.UTF_8);
                TailnetConfig cfg = GSON.fromJson(json, TailnetConfig.class);
                if (cfg != null) {
                    cfg.ensureDefaults(defaultHostname);
                    return cfg;
                }
            } catch (Exception e) {
                LOG.warn("Failed to parse Tailnet config at {}, recreating defaults", configPath, e);
            }
        }
        TailnetConfig fresh = new TailnetConfig();
        fresh.ensureDefaults(defaultHostname);
        save(fresh);
        return fresh;
    }

    public synchronized void save(TailnetConfig config) {
        try {
            Path parent = configPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = configPath.resolveSibling(configPath.getFileName().toString() + ".tmp");
            String json = GSON.toJson(config);
            Files.writeString(tmp, json, StandardCharsets.UTF_8);
            tryOwnerOnlyPermissions(tmp);
            try {
                Files.move(tmp, configPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, configPath, StandardCopyOption.REPLACE_EXISTING);
            }
            tryOwnerOnlyPermissions(configPath);
        } catch (IOException e) {
            LOG.error("Failed to save Tailnet config to {}", configPath, e);
        }
    }

    private static void tryOwnerOnlyPermissions(Path path) {
        try {
            Files.setPosixFilePermissions(path, OWNER_RW);
        } catch (UnsupportedOperationException | IOException ignored) {
            // Non-POSIX filesystem (e.g., Windows NTFS).
        }
    }
}

// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.core.platform;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * Extracts only the current OS/architecture's gzip-compressed Go tsnet helper
 * from the universal JAR once into the shared cache directory, verified by SHA-256.
 * Also supports an explicit external binary override for exotic CPU architectures.
 */
public final class HelperExtractor {
    private static final String RESOURCE_ROOT = "/META-INF/tailnet-helper/";
    private static final Set<PosixFilePermission> EXEC_PERMS = EnumSet.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE
    );

    private HelperExtractor() {
    }

    public record PlatformKey(String os, String arch, String binaryName) {
        public boolean isWindows() {
            return "windows".equals(os);
        }
    }

    public static PlatformKey detectPlatform() {
        return detectPlatform(
                System.getProperty("os.name", ""),
                System.getProperty("os.arch", "")
        );
    }

    public static PlatformKey detectPlatform(String osName, String osArch) {
        String osLower = osName.toLowerCase(Locale.ROOT);
        String archLower = osArch.toLowerCase(Locale.ROOT);

        String goOs;
        if (osLower.contains("win")) {
            goOs = "windows";
        } else if (osLower.contains("mac") || osLower.contains("darwin")) {
            goOs = "darwin";
        } else if (osLower.contains("linux")) {
            goOs = "linux";
        } else {
            goOs = osLower.replaceAll("[^a-z0-9]", "");
        }

        String goArch = switch (archLower) {
            case "x86_64", "amd64", "x64" -> "amd64";
            case "aarch64", "arm64" -> "arm64";
            case "x86", "i386", "i486", "i586", "i686" -> "386";
            case "riscv64" -> "riscv64";
            default -> archLower.replaceAll("[^a-z0-9]", "");
        };

        String ext = "windows".equals(goOs) ? ".exe" : "";
        return new PlatformKey(goOs, goArch, "tailnet-helper-" + goOs + "-" + goArch + ext);
    }

    public static Path resolveHelper(String externalOverridePath, Path cacheDir) throws IOException {
        if (externalOverridePath != null && !externalOverridePath.isBlank()) {
            Path external = Path.of(externalOverridePath.trim());
            if (!Files.isRegularFile(external)) {
                throw new IOException("Configured external helper binary not found: " + external);
            }
            if (!detectPlatform().isWindows() && !Files.isExecutable(external)) {
                throw new IOException("Configured external helper binary is not executable: " + external);
            }
            return external;
        }

        PlatformKey platform = detectPlatform();
        Map<String, String> manifest = readManifest();
        String expectedSha = manifest.get(platform.binaryName());
        if (expectedSha == null) {
            throw new IOException("No bundled tailnet-helper binary for " + platform.os() + "/" + platform.arch()
                    + ". Build tailnet-helper/ for this platform and set 'External helper path' in Tailnet Settings.");
        }

        Files.createDirectories(cacheDir);
        Path target = cacheDir.resolve(platform.binaryName());
        if (Files.isRegularFile(target)) {
            String currentSha = sha256File(target);
            if (expectedSha.equalsIgnoreCase(currentSha)) {
                ensureExecutable(target, platform);
                return target;
            }
        }

        String gzResource = RESOURCE_ROOT + platform.binaryName() + ".gz";
        try (InputStream raw = HelperExtractor.class.getResourceAsStream(gzResource)) {
            if (raw == null) {
                throw new IOException("Missing bundled helper resource: " + gzResource);
            }
            Path tmp = cacheDir.resolve(platform.binaryName() + ".tmp");
            MessageDigest md = newSha256();
            try (GZIPInputStream gz = new GZIPInputStream(raw);
                 DigestInputStream dis = new DigestInputStream(gz, md);
                 OutputStream out = Files.newOutputStream(tmp)) {
                dis.transferTo(out);
            }
            String actualSha = HexFormat.of().formatHex(md.digest());
            if (!expectedSha.equalsIgnoreCase(actualSha)) {
                Files.deleteIfExists(tmp);
                throw new IOException("Helper binary SHA-256 mismatch for " + platform.binaryName());
            }
            ensureExecutable(tmp, platform);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            ensureExecutable(target, platform);
            return target;
        }
    }

    private static Map<String, String> readManifest() throws IOException {
        Map<String, String> map = new HashMap<>();
        try (InputStream in = HelperExtractor.class.getResourceAsStream(RESOURCE_ROOT + "manifest.sha256")) {
            if (in == null) {
                return map;
            }
            try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    int eq = line.indexOf('=');
                    if (eq > 0 && eq + 1 < line.length()) {
                        map.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
                    }
                }
            }
        }
        return map;
    }

    private static String sha256File(Path path) throws IOException {
        MessageDigest md = newSha256();
        try (InputStream in = Files.newInputStream(path)) {
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) >= 0) {
                md.update(buf, 0, n);
            }
        }
        return HexFormat.of().formatHex(md.digest());
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static void ensureExecutable(Path path, PlatformKey platform) {
        if (platform.isWindows()) {
            return;
        }
        try {
            Files.setPosixFilePermissions(path, EXEC_PERMS);
        } catch (UnsupportedOperationException | IOException ignored) {
            path.toFile().setExecutable(true, true);
        }
    }
}

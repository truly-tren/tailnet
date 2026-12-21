// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.core.platform;

import java.awt.Desktop;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Pure-Java URL opener and clipboard helper that works cleanly on Linux Wayland/X11
 * (including Arch Linux) without depending on version-specific Minecraft internals.
 */
public final class BrowserLauncher {
    private BrowserLauncher() {
    }

    public static boolean openHttpUrl(String url) {
        if (url == null || url.isBlank()) {
            return false;
        }
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (IllegalArgumentException e) {
            return false;
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"https".equals(scheme) && !"http".equals(scheme)) {
            return false;
        }

        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        try {
            if (os.contains("win")) {
                new ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", uri.toString()).start();
                return true;
            }
            if (os.contains("mac") || os.contains("darwin")) {
                new ProcessBuilder("open", uri.toString()).start();
                return true;
            }
            new ProcessBuilder("xdg-open", uri.toString()).start();
            return true;
        } catch (IOException ignored) {
            try {
                if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                    Desktop.getDesktop().browse(uri);
                    return true;
                }
            } catch (Exception ignoredAgain) {
            }
            return false;
        }
    }

    public static boolean copyText(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        try {
            if (os.contains("win")) {
                return pipeToProcess(text, "clip");
            }
            if (os.contains("mac") || os.contains("darwin")) {
                return pipeToProcess(text, "pbcopy");
            }
            if (System.getenv("WAYLAND_DISPLAY") != null && pipeToProcess(text, "wl-copy")) {
                return true;
            }
            if (pipeToProcess(text, "xclip", "-selection", "clipboard")) {
                return true;
            }
            if (pipeToProcess(text, "xsel", "--clipboard", "--input")) {
                return true;
            }
        } catch (Exception ignored) {
        }
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean pipeToProcess(String text, String... command) {
        try {
            Process p = new ProcessBuilder(command).start();
            try (OutputStream out = p.getOutputStream()) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
            return p.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }
}

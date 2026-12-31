// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.core;

import dev.tailnet.core.config.ConfigStore;
import dev.tailnet.core.config.SavedDevice;
import dev.tailnet.core.config.ServerOverride;
import dev.tailnet.core.config.TailnetConfig;
import dev.tailnet.core.config.TailnetProfile;
import dev.tailnet.core.ipc.TailnetStatus;
import dev.tailnet.core.ipc.TunnelDialer;
import dev.tailnet.core.platform.HelperExtractor;
import dev.tailnet.core.platform.TailscaleAddressMatcher;
import dev.tailnet.core.slp.MinecraftSlpPinger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ConfigAndProtocolTest {

    @Test
    void hostnameSanitizationWorks() {
        assertEquals("mc-player-1", TailnetProfile.sanitizeHostname("MC_Player 1!!"));
        assertEquals("minecraft-tailnet", TailnetProfile.sanitizeHostname("   "));
        assertEquals("abc", TailnetProfile.sanitizeHostname("--abc--"));
    }

    @Test
    void configRoundTripAndMultiDevicePorts(@TempDir Path tempDir) {
        ConfigStore store = new ConfigStore(tempDir.resolve("config.json"));
        TailnetConfig cfg = store.load("mc-test");

        assertEquals(1, cfg.getProfiles().size());
        String pid = cfg.getActiveProfile().getId();

        SavedDevice dev1 = cfg.getOrCreateSavedDevice(pid, "node-1", "SMP", "100.64.0.10");
        assertTrue(dev1.addPort(25566));
        assertFalse(dev1.addPort(25566));
        assertFalse(dev1.addPort(70000));

        SavedDevice dev2 = cfg.getOrCreateSavedDevice(pid, "node-2", "Creative", "100.64.0.11");
        assertTrue(dev2.addPort(30000));

        store.save(cfg);

        TailnetConfig reloaded = store.load("fallback");
        assertEquals(pid, reloaded.getActiveProfileId());
        assertEquals(2, reloaded.getSavedDevices().size());
        assertTrue(reloaded.findSavedDevice(pid, "node-1").orElseThrow().getPorts().contains(25566));
        assertTrue(reloaded.findSavedDevice(pid, "node-2").orElseThrow().getPorts().contains(30000));
    }

    @Test
    void varIntRoundTrip() throws Exception {
        int[] samples = {0, 1, 127, 128, 25565, 65535, 2_097_151};
        for (int s : samples) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            MinecraftSlpPinger.writeVarInt(out, s);
            int decoded = MinecraftSlpPinger.readVarInt(new ByteArrayInputStream(out.toByteArray()));
            assertEquals(s, decoded);
        }
    }

    @Test
    void slpJsonParserExtractsFields() {
        String sample = """
                {
                  "version": {"name": "26.4.1", "protocol": 775},
                  "players": {"max": 20, "online": 4},
                  "description": {"text": "§aHello ", "extra": [{"text": "Tailnet!"}]},
                  "favicon": "data:image/png;base64,iVBORw0KGgo="
                }
                """;
        MinecraftSlpPinger.PingResult res = MinecraftSlpPinger.parseStatusJson(sample, 17L);
        assertTrue(res.online());
        assertEquals("26.4.1", res.version());
        assertEquals(775, res.protocolVersion());
        assertEquals(4, res.playersOnline());
        assertEquals(20, res.playersMax());
        assertEquals("Hello Tailnet!", res.motd());
        assertNotNull(res.iconBytes());
        assertTrue(res.iconBytes().length > 0);
        assertEquals(17L, res.latencyMs());
    }

    @Test
    void expiryBadgeAndHiddenAndOverrideRoundTrip(@TempDir Path tempDir) {
        TailnetStatus.PeerInfo noExpiry = new TailnetStatus.PeerInfo(
                "1", "pc", "pc.ts.net", java.util.List.of("100.64.0.2"),
                true, true, "", "", "linux", false, 0L, true, java.util.List.of()
        );
        assertEquals("", noExpiry.formatExpiryText(1_000_000L));

        TailnetStatus.PeerInfo daysLeft = new TailnetStatus.PeerInfo(
                "2", "pc", "pc.ts.net", java.util.List.of("100.64.0.3"),
                true, true, "", "", "linux", false, 1_000_000L + (14L * 86_400L + 100L), true, java.util.List.of()
        );
        assertEquals("14d left", daysLeft.formatExpiryText(1_000_000L));

        TailnetStatus.PeerInfo hoursLeft = new TailnetStatus.PeerInfo(
                "3", "pc", "pc.ts.net", java.util.List.of("100.64.0.4"),
                true, true, "", "", "linux", false, 1_000_000L + (5L * 3_600L), true, java.util.List.of()
        );
        assertEquals("5h left", hoursLeft.formatExpiryText(1_000_000L));

        TailnetStatus.PeerInfo expired = new TailnetStatus.PeerInfo(
                "4", "pc", "pc.ts.net", java.util.List.of("100.64.0.5"),
                true, true, "", "", "linux", true, 999L, true, java.util.List.of()
        );
        assertEquals("Expired", expired.formatExpiryText(1_000_000L));

        ConfigStore store = new ConfigStore(tempDir.resolve("config2.json"));
        TailnetConfig cfg = store.load("mc-test");
        String pid = cfg.getActiveProfileId();
        cfg.setNodeHidden(pid, "node-x", true);
        cfg.setOpenToLanTailscale(true);
        ServerOverride ov = cfg.getOrCreateServerOverride(pid, "node-y", 25565);
        ov.setCustomName("My SMP");
        ov.setPackPolicy(ServerOverride.PackPolicy.ENABLED);
        store.save(cfg);

        TailnetConfig reloaded = store.load("mc-test");
        assertTrue(reloaded.isNodeHidden(pid, "node-x"));
        assertTrue(reloaded.isOpenToLanTailscale());
        ServerOverride rov = reloaded.findServerOverride(pid, "node-y", 25565).orElseThrow();
        assertEquals("My SMP", rov.getCustomName());
        assertEquals(ServerOverride.PackPolicy.ENABLED, rov.getPackPolicy());
    }

    @Test
    void platformDetectionCoversStandardTargets() {
        assertEquals("tailnet-helper-linux-amd64", HelperExtractor.detectPlatform("Linux", "amd64").binaryName());
        assertEquals("tailnet-helper-linux-arm64", HelperExtractor.detectPlatform("Linux", "aarch64").binaryName());
        assertEquals("tailnet-helper-windows-amd64.exe", HelperExtractor.detectPlatform("Windows 11", "x86_64").binaryName());
        assertEquals("tailnet-helper-darwin-arm64", HelperExtractor.detectPlatform("Mac OS X", "aarch64").binaryName());
    }

    @Test
    void hostPortFormatsIpv6() {
        assertEquals("100.64.0.1:25565", TunnelDialer.formatHostPort("100.64.0.1", 25565));
        assertEquals("[fd7a:115c:a1e0::1]:25565", TunnelDialer.formatHostPort("fd7a:115c:a1e0::1", 25565));
    }

    @Test
    void tailscaleAddressMatcherDetectsTailnetHosts() {
        assertTrue(TailscaleAddressMatcher.isTailscaleHost("100.64.0.1", java.util.List.of()));
        assertTrue(TailscaleAddressMatcher.isTailscaleHost("100.127.255.254", java.util.List.of()));
        assertTrue(TailscaleAddressMatcher.isTailscaleHost("fd7a:115c:a1e0::1234", java.util.List.of()));
        assertTrue(TailscaleAddressMatcher.isTailscaleHost("smp.tail1234.ts.net", java.util.List.of()));
        assertFalse(TailscaleAddressMatcher.isTailscaleHost("100.63.0.1", java.util.List.of()));
        assertFalse(TailscaleAddressMatcher.isTailscaleHost("100.128.0.1", java.util.List.of()));
        assertFalse(TailscaleAddressMatcher.isTailscaleHost("127.0.0.1", java.util.List.of()));
        assertFalse(TailscaleAddressMatcher.isTailscaleHost("mc.hypixel.net", java.util.List.of()));
    }
}

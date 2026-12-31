// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client;

import dev.tailnet.core.TailnetService;
import dev.tailnet.core.config.TailnetProfile;
import dev.tailnet.core.ipc.TailnetStatus.NodeState;
import dev.tailnet.core.ipc.TailnetStatus.Snapshot;
import dev.tailnet.core.proxy.ActiveTunnelSession;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;

/**
 * Client Fabric entrypoint for Tailnet (universal JAR, environment: "*").
 */
public final class TailnetClientMod implements ClientModInitializer {
    public static final String MOD_ID = "tailnet";
    private static final Logger LOG = LoggerFactory.getLogger(MOD_ID);

    private static volatile TailnetService service;
    private static volatile NodeState lastLanNotifiedState = NodeState.DISCONNECTED;
    private static volatile String lastLanNotifiedUrl = "";

    @Override
    public void onInitializeClient() {
        String userName = "player";
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.getUser() != null && mc.getUser().getName() != null) {
                userName = mc.getUser().getName();
            }
        } catch (Throwable ignored) {
        }

        String defaultHost = TailnetProfile.sanitizeHostname("mc-" + userName);
        TailnetService svc = new TailnetService(defaultHost);
        service = svc;
        svc.setStateListener(snap -> handleClientStateUpdate(svc, snap));

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> ActiveTunnelSession.clear());
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> svc.close());
        Runtime.getRuntime().addShutdownHook(new Thread(svc::close, "tailnet-shutdown"));

        // Lazy background auto-reconnect so game startup stays fast and never blocks.
        svc.startIfAutoReconnect();
        LOG.info("Tailnet initialized (active profile: '{}')", svc.getConfig().getActiveProfile().getLabel());
    }

    private static void handleClientStateUpdate(TailnetService svc, Snapshot snap) {
        if (!svc.getConfig().isOpenToLanTailscale()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || !mc.hasSingleplayerServer()) {
            return;
        }
        IntegratedServer integrated = mc.getSingleplayerServer();
        if (integrated == null || !integrated.isPublished()) {
            return;
        }

        if (snap.isRunning()) {
            if (lastLanNotifiedState != NodeState.RUNNING) {
                lastLanNotifiedState = NodeState.RUNNING;
                lastLanNotifiedUrl = "";
                String ip = svc.getSelfAddress();
                int port = integrated.getPort();
                String addr = ip.isBlank() ? ":" + port : ip + ":" + port;
                mc.execute(() -> {
                    if (mc.player != null) {
                        mc.player.sendSystemMessage(
                                Component.literal("[Tailscale] World exposed at ").withStyle(ChatFormatting.GREEN)
                                        .append(Component.literal(addr).withStyle(ChatFormatting.WHITE))
                        );
                    }
                });
            }
            return;
        }

        if (snap.needsAuth()) {
            String url = snap.authUrl() == null ? "" : snap.authUrl();
            if (snap.state() != lastLanNotifiedState || (!url.isBlank() && !url.equals(lastLanNotifiedUrl))) {
                lastLanNotifiedState = snap.state();
                lastLanNotifiedUrl = url;
                String finalUrl = url;
                mc.execute(() -> {
                    if (mc.player == null) return;
                    MutableComponent msg = Component.literal("[Tailscale] Sign in required. Use ")
                            .withStyle(ChatFormatting.GOLD)
                            .append(Component.literal("/authkey (authkey)").withStyle(ChatFormatting.YELLOW));
                    if (!finalUrl.isBlank()) {
                        try {
                            msg.append(Component.literal(" [Browser Login]")
                                    .withStyle(style -> style
                                            .withColor(ChatFormatting.AQUA)
                                            .withUnderlined(true)
                                            .withClickEvent(new ClickEvent.OpenUrl(URI.create(finalUrl)))));
                        } catch (IllegalArgumentException ignored) {
                        }
                    }
                    mc.player.sendSystemMessage(msg);
                });
            }
            return;
        }

        lastLanNotifiedState = snap.state();
    }

    public static TailnetService service() {
        TailnetService svc = service;
        if (svc == null) {
            throw new IllegalStateException("TailnetClientMod has not initialized yet");
        }
        return svc;
    }
}

// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client;

import dev.tailnet.core.TailnetService;
import dev.tailnet.core.config.TailnetProfile;
import dev.tailnet.core.proxy.ActiveTunnelSession;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Client-only Fabric entrypoint for Tailnet.
 */
public final class TailnetClientMod implements ClientModInitializer {
    public static final String MOD_ID = "tailnet";
    private static final Logger LOG = LoggerFactory.getLogger(MOD_ID);

    private static volatile TailnetService service;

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

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> ActiveTunnelSession.clear());
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> svc.close());
        Runtime.getRuntime().addShutdownHook(new Thread(svc::close, "tailnet-shutdown"));

        // Lazy background auto-reconnect so game startup stays fast and never blocks.
        svc.startIfAutoReconnect();
        LOG.info("Tailnet initialized (active profile: '{}')", svc.getConfig().getActiveProfile().getLabel());
    }

    public static TailnetService service() {
        TailnetService svc = service;
        if (svc == null) {
            throw new IllegalStateException("TailnetClientMod has not initialized yet");
        }
        return svc;
    }
}

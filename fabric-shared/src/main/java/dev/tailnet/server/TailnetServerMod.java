// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.server;

import dev.tailnet.core.TailnetService;
import dev.tailnet.core.config.TailnetProfile;
import dev.tailnet.core.ipc.TailnetStatus.NodeState;
import dev.tailnet.core.ipc.TailnetStatus.Snapshot;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Dedicated server entrypoint for Tailnet (universal JAR, environment: "*").
 * Starts an embedded tsnet node, exposes the server's Minecraft TCP port over Tailscale,
 * prints console prompts with browser login link and /authkey usage when sign-in is required,
 * and registers a console-only /authkey command.
 */
public final class TailnetServerMod implements DedicatedServerModInitializer {
    private static final Logger LOG = LoggerFactory.getLogger("tailnet");

    private static volatile TailnetService service;
    private static volatile NodeState lastNotifiedState = NodeState.DISCONNECTED;
    private static volatile String lastNotifiedAuthUrl = "";

    @Override
    public void onInitializeServer() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                dispatcher.register(Commands.literal("authkey")
                        .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_OWNER)))
                        .then(Commands.argument("key", StringArgument.greedyString())
                                .executes(ctx -> {
                                    if (ctx.getSource().getPlayer() != null) {
                                        ctx.getSource().sendFailure(Component.literal("[Tailscale] Run /authkey from the server console only."));
                                        return 0;
                                    }
                                    TailnetService svc = service;
                                    if (svc == null) {
                                        ctx.getSource().sendFailure(Component.literal("[Tailscale] Service is not running."));
                                        return 0;
                                    }
                                    String raw = StringArgument.getString(ctx, "key").trim();
                                    if (raw.startsWith("(") && raw.endsWith(")") && raw.length() > 2) {
                                        raw = raw.substring(1, raw.length() - 1).trim();
                                    }
                                    if (raw.isEmpty()) {
                                        ctx.getSource().sendFailure(Component.literal("[Tailscale] Usage: /authkey <authkey>"));
                                        return 0;
                                    }
                                    svc.submitAuthKeyAsync(raw, false);
                                    ctx.getSource().sendSuccess(
                                            () -> Component.literal("[Tailscale] Auth key submitted (not logged)."),
                                            false
                                    );
                                    return 1;
                                })))
        );

        ServerLifecycleEvents.SERVER_STARTED.register(this::onServerStarted);
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            TailnetService svc = service;
            service = null;
            if (svc != null) {
                svc.close();
            }
        });
    }

    private void onServerStarted(MinecraftServer server) {
        int mcPort = server.getPort() > 0 ? server.getPort() : 25565;
        String defaultHost = TailnetProfile.sanitizeHostname("mc-server");
        TailnetService svc = new TailnetService(defaultHost);
        service = svc;

        svc.setStateListener(snap -> onStateUpdate(svc, mcPort, snap));
        svc.exposeServerPortAsync(mcPort, "127.0.0.1:" + mcPort);
        svc.connectActiveProfileAsync();
        LOG.info("Tailnet dedicated server initialized (target port: {})", mcPort);
    }

    private static void onStateUpdate(TailnetService svc, int mcPort, Snapshot snap) {
        if (snap.isRunning()) {
            if (lastNotifiedState != NodeState.RUNNING) {
                lastNotifiedState = NodeState.RUNNING;
                lastNotifiedAuthUrl = "";
                String ip = svc.getSelfAddress();
                String addr = ip.isBlank() ? ":" + mcPort : ip + ":" + mcPort;
                LOG.info("[Tailscale] Connected! Server available on Tailscale at {}", addr);
            }
            return;
        }
        if (snap.needsAuth()) {
            String url = snap.authUrl() == null ? "" : snap.authUrl();
            if (snap.state() != lastNotifiedState || (!url.isBlank() && !url.equals(lastNotifiedAuthUrl))) {
                lastNotifiedState = snap.state();
                lastNotifiedAuthUrl = url;
                if (url.isBlank()) {
                    url = svc.requestAuthUrlBlocking();
                    if (!url.isBlank()) {
                        lastNotifiedAuthUrl = url;
                    }
                }
                LOG.warn("[Tailscale] Sign in required to expose this server on Tailscale.");
                LOG.warn("[Tailscale] Run in console: /authkey (authkey)");
                if (!url.isBlank()) {
                    LOG.warn("[Tailscale] Or open browser login link: {}", url);
                }
            }
            return;
        }
        lastNotifiedState = snap.state();
    }
}

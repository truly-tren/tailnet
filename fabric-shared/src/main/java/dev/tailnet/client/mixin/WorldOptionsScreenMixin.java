// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.mixin;

import dev.tailnet.client.TailnetClientMod;
import dev.tailnet.core.TailnetService;
import dev.tailnet.core.ipc.TailnetStatus.Snapshot;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.WorldOptionsScreen;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.net.URI;

/**
 * Adds a persistent "Tailscale: ON/OFF" toggle to Minecraft 26.4.1's WorldOptionsScreen
 * (the Open to LAN / Multiplayer Options menu). When enabled and published, exposes the
 * integrated server port over Tailscale and posts host-only login prompts in chat if needed.
 */
@Mixin(WorldOptionsScreen.class)
public abstract class WorldOptionsScreenMixin {
    @Shadow
    private int port;

    @Inject(method = "multiplayerOptions", at = @At("RETURN"))
    private void tailnet$addOpenToLanToggle(LinearLayout layout, IntegratedServer server, CallbackInfo ci) {
        TailnetService svc = TailnetClientMod.service();
        boolean current = svc.getConfig().isOpenToLanTailscale();
        CycleButton<Boolean> toggle = CycleButton.onOffBuilder(current)
                .create(
                        Component.translatable("tailnet.lan.toggle"),
                        (btn, enabled) -> {
                            svc.getConfig().setOpenToLanTailscale(enabled);
                            svc.saveConfig();
                            if (server.isPublished()) {
                                int activePort = server.getPort();
                                if (enabled) {
                                    tailnet$startLanExposure(activePort);
                                } else {
                                    svc.unexposeServerPortAsync(activePort);
                                }
                            }
                        }
                );
        toggle.setWidth(200);
        layout.addChild(toggle);
    }

    @Inject(method = "publish", at = @At("RETURN"))
    private void tailnet$onPublish(IntegratedServer server, MinecraftServer.MultiplayerScope scope, CallbackInfo ci) {
        TailnetService svc = TailnetClientMod.service();
        if (scope == MinecraftServer.MultiplayerScope.LAN && svc.getConfig().isOpenToLanTailscale()) {
            tailnet$startLanExposure(this.port);
        } else if (scope == MinecraftServer.MultiplayerScope.OFF) {
            svc.unexposeServerPortAsync(this.port);
        }
    }

    @Unique
    private static void tailnet$startLanExposure(int targetPort) {
        TailnetService svc = TailnetClientMod.service();
        svc.exposeServerPortAsync(targetPort, "127.0.0.1:" + targetPort);

        Snapshot snap = svc.getSnapshot();
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        if (snap.isRunning()) {
            String ip = svc.getSelfAddress();
            String addr = ip.isBlank() ? String.valueOf(targetPort) : ip + ":" + targetPort;
            mc.player.sendSystemMessage(
                    Component.literal("[Tailscale] World exposed at ").withStyle(ChatFormatting.GREEN)
                            .append(Component.literal(addr).withStyle(ChatFormatting.WHITE))
            );
        } else if (snap.needsAuth()) {
            tailnet$notifyHostAuthNeeded(mc, svc);
        }
    }

    @Unique
    private static void tailnet$notifyHostAuthNeeded(Minecraft mc, TailnetService svc) {
        if (mc.player == null) return;
        MutableComponent msg = Component.literal("[Tailscale] Sign in required. Use ")
                .withStyle(ChatFormatting.GOLD)
                .append(Component.literal("/authkey (authkey)").withStyle(ChatFormatting.YELLOW));
        String url = svc.getLastAuthUrl();
        if (url != null && !url.isBlank()) {
            try {
                MutableComponent link = Component.literal(" [Browser Login]")
                        .withStyle(style -> style
                                .withColor(ChatFormatting.AQUA)
                                .withUnderlined(true)
                                .withClickEvent(new ClickEvent.OpenUrl(URI.create(url))));
                msg.append(link);
            } catch (IllegalArgumentException ignored) {
            }
        }
        mc.player.sendSystemMessage(msg);
    }
}

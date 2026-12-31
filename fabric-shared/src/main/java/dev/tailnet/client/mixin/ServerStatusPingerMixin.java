// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.mixin;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import dev.tailnet.client.TailnetClientMod;
import dev.tailnet.core.TailnetService;
import dev.tailnet.core.ipc.TailnetStatus.PeerInfo;
import dev.tailnet.core.platform.TailscaleAddressMatcher;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.ServerStatusPinger;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.protocol.status.ServerStatus;
import net.minecraft.server.network.EventLoopGroupHolder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.time.Instant;
import java.util.List;

/**
 * Intercepts SLP pings for ANY Tailscale IP / *.ts.net / known peer when embedded
 * Tailnet is running, routing them over tsnet so standard vanilla servers.dat entries
 * display live MOTD, server icons, player counts, and optional dark-gray key expiry.
 */
@Mixin(ServerStatusPinger.class)
public abstract class ServerStatusPingerMixin {
    @Inject(method = "pingServer", at = @At("HEAD"), cancellable = true)
    private void tailnet$pingTailscaleHost(ServerData serverData,
                                           Runnable onPersistentDataChanged,
                                           Runnable onStatusChanged,
                                           EventLoopGroupHolder eventLoopGroupHolder,
                                           CallbackInfo ci) {
        TailnetService service = TailnetClientMod.service();
        if (!service.getSnapshot().isRunning() || serverData.ip == null || serverData.ip.isBlank()) {
            return;
        }
        ServerAddress addr = ServerAddress.parseString(serverData.ip);
        String host = addr.getHost();
        if (!TailscaleAddressMatcher.isTailscaleHost(host, service.getPeers())) {
            return;
        }
        ci.cancel();

        PeerInfo peer = service.findPeerByHost(host);
        String expiryText = peer != null ? peer.formatExpiryText(Instant.now().getEpochSecond()) : "";
        if (peer != null && !peer.online()) {
            tailnet$applyOffline(serverData, expiryText, onStatusChanged);
            return;
        }

        serverData.setState(ServerData.State.PINGING);
        serverData.motd = Component.translatable("multiplayer.status.pinging");
        serverData.status = tailnet$expiryOnly(expiryText);
        onStatusChanged.run();

        Minecraft mc = Minecraft.getInstance();
        service.pingHostAsync(host, addr.getPort(), result -> mc.execute(() -> {
            if (result == null || !result.online()) {
                tailnet$applyOffline(serverData, expiryText, onStatusChanged);
                return;
            }
            serverData.setState(ServerData.State.SUCCESSFUL);
            serverData.ping = result.latencyMs();
            serverData.protocol = result.protocolVersion();
            serverData.version = Component.literal(result.version());
            serverData.players = new ServerStatus.Players(result.playersMax(), result.playersOnline(), List.of());
            serverData.motd = tailnet$parseMotd(result.descriptionJson(), result.motd());
            serverData.status = tailnet$buildStatus(result.playersOnline(), result.playersMax(), expiryText);

            byte[] icon = result.iconBytes();
            if (icon != null && icon.length > 0) {
                try {
                    serverData.setIconBytes(ServerData.validateIcon(icon));
                } catch (Exception ignored) {
                    serverData.setIconBytes(null);
                }
            }
            onPersistentDataChanged.run();
            onStatusChanged.run();
        }));
    }

    @Unique
    private static void tailnet$applyOffline(ServerData serverData, String expiryText, Runnable onStatusChanged) {
        serverData.setState(ServerData.State.UNREACHABLE);
        serverData.ping = -1L;
        serverData.motd = Component.translatable("multiplayer.status.cannot_connect").withStyle(ChatFormatting.DARK_RED);
        serverData.status = tailnet$expiryOnly(expiryText);
        onStatusChanged.run();
    }

    @Unique
    private static Component tailnet$expiryOnly(String expiryText) {
        if (expiryText == null || expiryText.isBlank()) {
            return Component.empty();
        }
        return Component.literal("(" + expiryText + ")").withStyle(ChatFormatting.DARK_GRAY);
    }

    @Unique
    private static Component tailnet$buildStatus(int online, int max, String expiryText) {
        MutableComponent base = ServerStatusPinger.formatPlayerCount(online, max).copy();
        if (expiryText != null && !expiryText.isBlank()) {
            base.append(Component.literal(" (" + expiryText + ")").withStyle(ChatFormatting.DARK_GRAY));
        }
        return base;
    }

    @Unique
    private static Component tailnet$parseMotd(String descJson, String fallbackPlain) {
        if (descJson != null && !descJson.isBlank()) {
            try {
                JsonElement el = JsonParser.parseString(descJson);
                return ComponentSerialization.CODEC.parse(JsonOps.INSTANCE, el)
                        .result()
                        .orElseGet(() -> Component.literal(fallbackPlain == null ? "" : fallbackPlain));
            } catch (Exception ignored) {
            }
        }
        return Component.literal(fallbackPlain == null ? "" : fallbackPlain);
    }
}

// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.mixin;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import dev.tailnet.client.TailnetClientMod;
import dev.tailnet.client.gui.TailscaleServerData;
import dev.tailnet.core.TailnetService.ServerTarget;
import dev.tailnet.core.slp.MinecraftSlpPinger.PingResult;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.ServerStatusPinger;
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

import java.util.List;

/**
 * Intercepts vanilla SLP pings for {@link TailscaleServerData} entries and routes them
 * through Tailnet's embedded Go {@code tsnet} tunnel instead of the OS network stack.
 */
@Mixin(ServerStatusPinger.class)
public abstract class ServerStatusPingerMixin {
    @Inject(method = "pingServer", at = @At("HEAD"), cancellable = true)
    private void tailnet$pingTailscaleServer(ServerData serverData,
                                             Runnable onPersistentDataChanged,
                                             Runnable onStatusChanged,
                                             EventLoopGroupHolder eventLoopGroupHolder,
                                             CallbackInfo ci) {
        if (!(serverData instanceof TailscaleServerData tsd)) {
            return;
        }
        ci.cancel();

        ServerTarget target = tsd.target();
        if (!target.online()) {
            tailnet$applyOffline(tsd, target, onStatusChanged);
            return;
        }

        tsd.setState(ServerData.State.PINGING);
        tsd.motd = Component.translatable("multiplayer.status.pinging");
        tsd.status = tailnet$expiryOnly(target.expiryText());
        onStatusChanged.run();

        Minecraft mc = Minecraft.getInstance();
        TailnetClientMod.service().pingTargetAsync(target, result -> mc.execute(() -> {
            if (result == null || !result.online()) {
                tailnet$applyOffline(tsd, target, onStatusChanged);
                return;
            }
            tsd.setState(ServerData.State.SUCCESSFUL);
            tsd.ping = result.latencyMs();
            tsd.protocol = result.protocolVersion();
            tsd.version = Component.literal(result.version());
            tsd.players = new ServerStatus.Players(result.playersMax(), result.playersOnline(), List.of());
            tsd.motd = tailnet$parseMotd(result.descriptionJson(), result.motd());
            tsd.status = tailnet$buildStatus(result.playersOnline(), result.playersMax(), target.expiryText());

            byte[] icon = result.iconBytes();
            if (icon != null && icon.length > 0) {
                try {
                    tsd.setIconBytes(ServerData.validateIcon(icon));
                } catch (Exception ignored) {
                    tsd.setIconBytes(null);
                }
            }
            onPersistentDataChanged.run();
            onStatusChanged.run();
        }));
    }

    @Unique
    private static void tailnet$applyOffline(TailscaleServerData tsd, ServerTarget target, Runnable onStatusChanged) {
        tsd.setState(ServerData.State.UNREACHABLE);
        tsd.ping = -1L;
        tsd.motd = Component.translatable("multiplayer.status.cannot_connect").withStyle(ChatFormatting.DARK_RED);
        tsd.status = tailnet$expiryOnly(target.expiryText());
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

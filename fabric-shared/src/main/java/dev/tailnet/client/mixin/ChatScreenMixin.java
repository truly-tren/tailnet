// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.mixin;

import dev.tailnet.client.TailnetClientMod;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Intercepts "/authkey ..." client-side on singleplayer / Open to LAN worlds so the key
 * is NEVER sent over chat, NEVER stored in command history, and NEVER written to logs.
 */
@Mixin(ChatScreen.class)
public abstract class ChatScreenMixin {
    @Shadow
    public abstract String normalizeChatMessage(String message);

    @Inject(method = "handleChatInput", at = @At("HEAD"), cancellable = true)
    private void tailnet$interceptAuthKey(String message, boolean addToRecentChat, CallbackInfo ci) {
        String normalized = this.normalizeChatMessage(message);
        if (normalized == null) return;
        String trimmed = normalized.trim();
        String lower = trimmed.toLowerCase();
        if (!lower.startsWith("/authkey ") && !lower.equals("/authkey")) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (!mc.hasSingleplayerServer()) {
            return;
        }
        String rawArg = trimmed.length() > "/authkey".length()
                ? trimmed.substring("/authkey".length()).trim()
                : "";
        if (rawArg.startsWith("(") && rawArg.endsWith(")") && rawArg.length() > 2) {
            rawArg = rawArg.substring(1, rawArg.length() - 1).trim();
        }
        if (rawArg.isEmpty()) {
            if (mc.player != null) {
                mc.player.sendSystemMessage(
                        Component.literal("[Tailscale] Usage: /authkey <your-auth-key>").withStyle(ChatFormatting.YELLOW)
                );
            }
            ci.cancel();
            return;
        }
        TailnetClientMod.service().submitAuthKeyAsync(rawArg, false);
        if (mc.player != null) {
            mc.player.sendSystemMessage(
                    Component.literal("[Tailscale] Auth key submitted (omitted from chat and logs).")
                            .withStyle(ChatFormatting.GREEN)
            );
        }
        ci.cancel();
    }
}

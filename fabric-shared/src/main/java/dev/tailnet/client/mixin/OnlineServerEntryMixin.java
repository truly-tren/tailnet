// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.mixin;

import dev.tailnet.client.gui.TailscaleServerData;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Shows "Offline" as the ping bar hover tooltip on unreachable Tailscale servers.
 */
@Mixin(ServerSelectionList.OnlineServerEntry.class)
public abstract class OnlineServerEntryMixin {
    @Shadow
    @Final
    private ServerData serverData;

    @Shadow
    private Component statusIconTooltip;

    @Inject(method = "refreshStatus", at = @At("RETURN"), require = 0)
    private void tailnet$offlineTooltip(CallbackInfo ci) {
        if (this.serverData instanceof TailscaleServerData
                && this.serverData.state() == ServerData.State.UNREACHABLE) {
            this.statusIconTooltip = Component.translatable("tailnet.status.offline");
        }
    }
}

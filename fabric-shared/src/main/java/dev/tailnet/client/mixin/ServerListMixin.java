// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.mixin;

import dev.tailnet.client.gui.TailscaleServerData;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.ServerList;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * Keeps {@link TailscaleServerData} entries out of {@code servers.dat} so Tailscale peers
 * remain live/dynamic while user-edited names, resource pack policies, and hidden flags
 * persist cleanly in Tailnet's own config.json.
 */
@Mixin(ServerList.class)
public abstract class ServerListMixin {
    @Shadow
    @Final
    private List<ServerData> serverList;

    @Unique
    private List<IndexedEntry> tailnet$stashed;

    @Inject(method = "save", at = @At("HEAD"))
    private void tailnet$stripBeforeSave(CallbackInfo ci) {
        List<IndexedEntry> stashed = new ArrayList<>();
        for (int i = this.serverList.size() - 1; i >= 0; i--) {
            ServerData data = this.serverList.get(i);
            if (data instanceof TailscaleServerData) {
                stashed.add(new IndexedEntry(i, data));
                this.serverList.remove(i);
            }
        }
        this.tailnet$stashed = stashed.isEmpty() ? null : stashed;
    }

    @Inject(method = "save", at = @At("RETURN"))
    private void tailnet$restoreAfterSave(CallbackInfo ci) {
        List<IndexedEntry> stashed = this.tailnet$stashed;
        this.tailnet$stashed = null;
        if (stashed == null) {
            return;
        }
        for (int i = stashed.size() - 1; i >= 0; i--) {
            IndexedEntry entry = stashed.get(i);
            int idx = Math.min(entry.index(), this.serverList.size());
            this.serverList.add(idx, entry.data());
        }
    }

    @Inject(method = "saveSingleServer", at = @At("HEAD"), cancellable = true)
    private static void tailnet$skipSaveSingle(ServerData data, CallbackInfo ci) {
        if (data instanceof TailscaleServerData) {
            ci.cancel();
        }
    }

    @Unique
    private record IndexedEntry(int index, ServerData data) {
    }
}

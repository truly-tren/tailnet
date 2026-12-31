// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.mixin;

import dev.tailnet.client.TailnetClientMod;
import dev.tailnet.client.gui.TailscaleHeaderEntry;
import dev.tailnet.client.gui.TailscaleListAccess;
import dev.tailnet.client.gui.TailscaleServerEntry;
import dev.tailnet.core.TailnetService;
import dev.tailnet.core.TailnetService.ServerTarget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Adds a separate "Tailscale Servers" section below LAN Servers in the Multiplayer list.
 */
@Mixin(ServerSelectionList.class)
public abstract class ServerSelectionListMixin implements TailscaleListAccess {
    @Shadow
    @Final
    private JoinMultiplayerScreen screen;

    @Shadow
    private void refreshEntries() {
        throw new AssertionError();
    }

    @Unique
    private final TailscaleHeaderEntry tailnet$header = new TailscaleHeaderEntry();

    @Unique
    private final List<TailscaleServerEntry> tailnet$entries = new ArrayList<>();

    @Unique
    private int tailnet$lastSignature = 0;

    @ModifyArg(
            method = "refreshEntries",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/screens/multiplayer/ServerSelectionList;replaceEntries(Ljava/util/Collection;)V"
            ),
            index = 0
    )
    private Collection<ServerSelectionList.Entry> tailnet$appendTailscaleSection(
            Collection<ServerSelectionList.Entry> original) {
        if (this.tailnet$entries.isEmpty()) {
            return original;
        }
        List<ServerSelectionList.Entry> combined = new ArrayList<>(original.size() + 1 + this.tailnet$entries.size());
        combined.addAll(original);
        combined.add(this.tailnet$header);
        combined.addAll(this.tailnet$entries);
        return combined;
    }

    @Override
    public void tailnet$refreshTailscaleServers() {
        TailnetService service = TailnetClientMod.service();
        List<ServerTarget> targets = service.buildServerTargets();
        int sig = computeSignature(targets);
        if (sig == this.tailnet$lastSignature) {
            return;
        }
        this.tailnet$lastSignature = sig;
        this.tailnet$closeTailscaleEntries();
        Minecraft mc = Minecraft.getInstance();
        for (ServerTarget target : targets) {
            this.tailnet$entries.add(new TailscaleServerEntry(this.screen, mc, target));
        }
        this.refreshEntries();
    }

    @Override
    public void tailnet$closeTailscaleEntries() {
        for (TailscaleServerEntry entry : this.tailnet$entries) {
            entry.close();
        }
        this.tailnet$entries.clear();
    }

    @Inject(method = "removed", at = @At("HEAD"))
    private void tailnet$cleanupOnRemoved(CallbackInfo ci) {
        this.tailnet$closeTailscaleEntries();
        this.tailnet$lastSignature = 0;
    }

    @Unique
    private static int computeSignature(List<ServerTarget> list) {
        int h = 1;
        for (ServerTarget t : list) {
            h = 31 * h + t.key().hashCode();
            h = 31 * h + t.displayName().hashCode();
            h = 31 * h + (t.online() ? 1 : 0);
            h = 31 * h + t.expiryText().hashCode();
            h = 31 * h + t.packPolicy().hashCode();
        }
        return h;
    }
}

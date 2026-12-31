// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.mixin;

import dev.tailnet.client.TailnetClientMod;
import dev.tailnet.core.TailnetService;
import dev.tailnet.core.platform.TailscaleAddressMatcher;
import dev.tailnet.core.proxy.ActiveTunnelSession;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.TransferState;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Automatically tunnels ANY connection to a Tailscale IP / *.ts.net / known peer
 * through embedded tsnet when Tailnet is running. Covers Multiplayer list, Add Server,
 * Direct Connection, and Quick Play without locking servers behind custom menus.
 */
@Mixin(ConnectScreen.class)
public abstract class ConnectScreenMixin {
    @Inject(method = "startConnecting", at = @At("HEAD"), cancellable = true)
    private static void tailnet$tunnelTailscaleConnect(Screen parent,
                                                       Minecraft minecraft,
                                                       ServerAddress address,
                                                       ServerData serverData,
                                                       boolean isQuickPlay,
                                                       TransferState transferState,
                                                       CallbackInfo ci) {
        TailnetService service = TailnetClientMod.service();
        if (!service.getSnapshot().isRunning()) {
            return;
        }
        String host = address.getHost();
        if (!TailscaleAddressMatcher.isTailscaleHost(host, service.getPeers())) {
            return;
        }
        try {
            ActiveTunnelSession.Session session = service.openGameTunnel(host, address.getPort());
            ServerAddress localAddr = ServerAddress.parseString("127.0.0.1:" + session.tcpProxy().localPort());
            ci.cancel();
            ConnectScreen.startConnecting(parent, minecraft, localAddr, serverData, isQuickPlay, transferState);
        } catch (Exception ignored) {
            // Fall through to vanilla connect so the user sees a normal connection error.
        }
    }
}

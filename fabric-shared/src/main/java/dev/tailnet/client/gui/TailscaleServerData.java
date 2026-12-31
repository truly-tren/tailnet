// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.gui;

import dev.tailnet.core.TailnetService.ServerTarget;
import net.minecraft.client.multiplayer.ServerData;

/**
 * Standard Minecraft {@link ServerData} representing a discovered Tailscale peer.
 * Lives inside vanilla's {@code ServerList} so it renders in vanilla AND custom
 * Multiplayer UIs (including OneClient/Polyfrost), while {@code ServerListMixin}
 * ensures it is never persisted into {@code servers.dat}.
 */
public final class TailscaleServerData extends ServerData {
    private final ServerTarget target;

    public TailscaleServerData(ServerTarget target) {
        super(target.displayName(), target.addressWithPort(), ServerData.Type.OTHER);
        this.target = target;
        this.setResourcePackStatus(TailnetEditServerScreen.toVanillaPackStatus(target.packPolicy()));
    }

    public ServerTarget target() {
        return target;
    }
}

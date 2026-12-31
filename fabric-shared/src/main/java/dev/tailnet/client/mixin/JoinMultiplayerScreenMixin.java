// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.mixin;

import dev.tailnet.client.TailnetClientMod;
import dev.tailnet.client.gui.TailscaleServersScreen;
import dev.tailnet.core.TailnetService;
import dev.tailnet.core.TailnetService.ServerTarget;
import dev.tailnet.core.ipc.TailnetStatus.PeerInfo;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.ServerList;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Keeps Tailscale integration minimal and vanilla-native:
 * - Shrinks Edit, Delete, Refresh, and Back to fit the "Tailscale Servers" button.
 * - Automatically adds non-hidden Tailscale peers straight into vanilla servers.dat
 *   with their IPv4 as default name and address.
 * - Deleting an auto-added Tailscale peer hides it so it stays removed until unhidden
 *   from Tailscale Servers -> Hidden Devices.
 */
@Mixin(JoinMultiplayerScreen.class)
public abstract class JoinMultiplayerScreenMixin extends Screen {
    private static final String EDIT_KEY = "selectServer.edit";
    private static final String DELETE_KEY = "selectServer.delete";
    private static final String REFRESH_KEY = "selectServer.refresh";
    private static final String TAILSCALE_BTN_KEY = "tailnet.multiplayer.button";
    private static final int ROW_GAP = 4;
    private static final int EDIT_W = 44;
    private static final int DELETE_W = 48;
    private static final int REFRESH_W = 52;
    private static final int TAILSCALE_W = 104;
    private static final int BACK_W = 44;

    @Shadow
    protected ServerSelectionList serverSelectionList;

    @Shadow
    private ServerList servers;

    @Unique
    private Button tailnet$tailscaleButton;

    @Unique
    private int tailnet$tickCounter = 0;

    protected JoinMultiplayerScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init", at = @At("RETURN"))
    private void tailnet$initTailscaleUi(CallbackInfo ci) {
        this.tailnet$tailscaleButton = null;
        for (GuiEventListener child : this.children()) {
            if (child instanceof Button btn && hasKey(btn, TAILSCALE_BTN_KEY)) {
                this.tailnet$tailscaleButton = btn;
                break;
            }
        }
        if (this.tailnet$tailscaleButton == null) {
            this.tailnet$tailscaleButton = Button.builder(
                            Component.translatable(TAILSCALE_BTN_KEY),
                            b -> {
                                if (this.minecraft != null) {
                                    this.minecraft.gui.setScreen(new TailscaleServersScreen(this));
                                }
                            })
                    .width(TAILSCALE_W)
                    .build();
            this.addRenderableWidget(this.tailnet$tailscaleButton);
        }

        this.tailnet$layoutFooterRow();
        TailnetClientMod.service().refreshStatusAndPingAsync();
        this.tailnet$autoAddMissingPeers();
    }

    @Inject(method = "repositionElements", at = @At("RETURN"))
    private void tailnet$repositionTailscaleButton(CallbackInfo ci) {
        this.tailnet$layoutFooterRow();
    }

    @Unique
    private void tailnet$layoutFooterRow() {
        Button edit = null;
        Button delete = null;
        Button refresh = null;
        Button back = null;
        for (GuiEventListener child : this.children()) {
            if (!(child instanceof Button btn)) continue;
            if (hasKey(btn, EDIT_KEY)) edit = btn;
            else if (hasKey(btn, DELETE_KEY)) delete = btn;
            else if (hasKey(btn, REFRESH_KEY)) refresh = btn;
            else if (btn.getMessage().equals(CommonComponents.GUI_BACK) || hasKey(btn, "gui.back")) back = btn;
        }
        if (edit == null || delete == null || refresh == null || back == null || this.tailnet$tailscaleButton == null) {
            return;
        }

        int totalW = EDIT_W + DELETE_W + REFRESH_W + TAILSCALE_W + BACK_W + ROW_GAP * 4;
        int x = this.width / 2 - totalW / 2;
        int y = edit.getY();

        edit.setPosition(x, y);
        edit.setWidth(EDIT_W);
        x += EDIT_W + ROW_GAP;

        delete.setPosition(x, y);
        delete.setWidth(DELETE_W);
        x += DELETE_W + ROW_GAP;

        refresh.setPosition(x, y);
        refresh.setWidth(REFRESH_W);
        x += REFRESH_W + ROW_GAP;

        this.tailnet$tailscaleButton.setPosition(x, y);
        this.tailnet$tailscaleButton.setWidth(TAILSCALE_W);
        x += TAILSCALE_W + ROW_GAP;

        back.setPosition(x, y);
        back.setWidth(BACK_W);
    }

    @Inject(method = "tick", at = @At("RETURN"))
    private void tailnet$tickAutoAdd(CallbackInfo ci) {
        tailnet$tickCounter++;
        if (tailnet$tickCounter % 20 == 0) {
            this.tailnet$autoAddMissingPeers();
        }
    }

    @Inject(method = "deleteCallback", at = @At("HEAD"))
    private void tailnet$hideDeletedTailscalePeer(boolean confirmed, CallbackInfo ci) {
        if (!confirmed || this.serverSelectionList == null) {
            return;
        }
        ServerSelectionList.Entry selected = this.serverSelectionList.getSelected();
        if (!(selected instanceof ServerSelectionList.OnlineServerEntry entry)) {
            return;
        }
        ServerData data = entry.getServerData();
        if (data == null || data.ip == null || data.ip.isBlank()) {
            return;
        }
        TailnetService service = TailnetClientMod.service();
        ServerAddress addr = ServerAddress.parseString(data.ip);
        PeerInfo peer = service.findPeerByHost(addr.getHost());
        if (peer != null) {
            service.setNodeHidden(service.getConfig().getActiveProfile().getId(), peer.id(), true);
        }
    }

    @Unique
    private void tailnet$autoAddMissingPeers() {
        if (this.servers == null || this.serverSelectionList == null) {
            return;
        }
        TailnetService service = TailnetClientMod.service();
        if (!service.getSnapshot().isRunning()) {
            return;
        }
        boolean added = false;
        for (ServerTarget target : service.buildServerTargets()) {
            String wantedAddr = target.addressWithPort();
            if (tailnet$containsAddress(wantedAddr)) {
                continue;
            }
            ServerData entry = new ServerData(target.host(), wantedAddr, ServerData.Type.OTHER);
            this.servers.add(entry, false);
            added = true;
        }
        if (added) {
            this.servers.save();
            this.serverSelectionList.updateOnlineServers(this.servers);
            this.serverSelectionList.pingVisibleServers();
        }
    }

    @Unique
    private boolean tailnet$containsAddress(String address) {
        ServerAddress wanted = ServerAddress.parseString(address);
        for (int i = 0; i < this.servers.size(); i++) {
            ServerData existing = this.servers.get(i);
            if (existing == null || existing.ip == null) continue;
            ServerAddress cur = ServerAddress.parseString(existing.ip);
            if (cur.getHost().equalsIgnoreCase(wanted.getHost()) && cur.getPort() == wanted.getPort()) {
                return true;
            }
        }
        return false;
    }

    @Unique
    private static boolean hasKey(Button btn, String key) {
        return btn.getMessage().getContents() instanceof TranslatableContents tc
                && key.equals(tc.getKey());
    }
}

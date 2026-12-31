// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.mixin;

import dev.tailnet.client.TailnetClientMod;
import dev.tailnet.client.gui.TailnetEditServerScreen;
import dev.tailnet.client.gui.TailscaleServerData;
import dev.tailnet.client.gui.TailscaleServersScreen;
import dev.tailnet.core.TailnetService;
import dev.tailnet.core.TailnetService.ServerTarget;
import dev.tailnet.core.proxy.ActiveTunnelSession;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.ConnectScreen;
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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Integrates Tailscale Servers directly into Minecraft's standard {@link ServerList}
 * so peers show up cleanly in both vanilla and custom Multiplayer UIs (like OneClient):
 * - Shrinks Edit, Delete, Refresh, and Back horizontally (308px total) to fit "Tailscale Servers".
 * - Syncs visible Tailscale peers as {@link TailscaleServerData} entries inside {@code servers}.
 * - Intercepts Join (tunnels over tsnet), Edit (TailnetEditServerScreen with Hide Device),
 *   and selection state.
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

    @Shadow
    private Button joinButton;

    @Shadow
    private Button editButton;

    @Shadow
    private Button deleteButton;

    @Unique
    private Button tailnet$tailscaleButton;

    @Unique
    private int tailnet$tickCounter = 0;

    @Unique
    private int tailnet$lastSignature = 0;

    @Unique
    private int tailnet$lastFooterCount = -1;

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
        this.tailnet$lastSignature = 0;
        TailnetClientMod.service().refreshStatusAndPingAsync();
        this.tailnet$syncServersIntoList(true);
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

        int y = edit.getY();
        // Collect any extra buttons placed on the same footer row by other mods (e.g., PolyPlus's Sort button).
        List<Button> extras = new ArrayList<>();
        for (GuiEventListener child : this.children()) {
            if (!(child instanceof Button btn)) continue;
            if (btn == edit || btn == delete || btn == refresh || btn == back || btn == this.tailnet$tailscaleButton) {
                continue;
            }
            if (Math.abs(btn.getY() - y) <= 2) {
                extras.add(btn);
            }
        }
        extras.sort(Comparator.comparingInt(Button::getX));

        List<Button> row = new ArrayList<>(5 + extras.size());
        row.add(edit);
        row.add(delete);
        row.add(refresh);
        row.add(this.tailnet$tailscaleButton);
        row.addAll(extras);
        row.add(back);
        this.tailnet$lastFooterCount = row.size();

        int gaps = ROW_GAP * (row.size() - 1);
        int maxRowW = Math.min(Math.max(308, this.width - 20), 420);
        int totalW = 0;
        List<Integer> widths = new ArrayList<>(row.size());
        for (Button btn : row) {
            int w;
            if (btn == edit) w = EDIT_W;
            else if (btn == delete) w = DELETE_W;
            else if (btn == refresh) w = REFRESH_W;
            else if (btn == this.tailnet$tailscaleButton) w = TAILSCALE_W;
            else if (btn == back) w = BACK_W;
            else w = Math.max(40, Math.min(74, this.font.width(btn.getMessage()) + 8));
            widths.add(w);
            totalW += w;
        }
        if (totalW + gaps > maxRowW && totalW > 0) {
            int avail = Math.max(row.size() * 24, maxRowW - gaps);
            int scaledTotal = 0;
            for (int i = 0; i < widths.size(); i++) {
                int sw = Math.max(24, (int) Math.floor((double) widths.get(i) * avail / totalW));
                widths.set(i, sw);
                scaledTotal += sw;
            }
            totalW = scaledTotal;
        }

        int x = this.width / 2 - (totalW + gaps) / 2;
        for (int i = 0; i < row.size(); i++) {
            Button btn = row.get(i);
            int w = widths.get(i);
            btn.setPosition(x, y);
            btn.setWidth(w);
            x += w + ROW_GAP;
        }
    }

    @Inject(method = "tick", at = @At("RETURN"))
    private void tailnet$tickTailscaleList(CallbackInfo ci) {
        tailnet$tickCounter++;
        // Re-layout if another mod (e.g., PolyPlus) added/resized a footer button after our init().
        if (this.tailnet$tailscaleButton != null && this.editButton != null) {
            int y = this.editButton.getY();
            int count = 0;
            for (GuiEventListener child : this.children()) {
                if (child instanceof Button btn && Math.abs(btn.getY() - y) <= 2) count++;
            }
            if (count != this.tailnet$lastFooterCount) {
                this.tailnet$layoutFooterRow();
            }
        }
        if (tailnet$tickCounter % 15 == 0) {
            this.tailnet$syncServersIntoList(false);
        }
    }

    @Unique
    private void tailnet$syncServersIntoList(boolean force) {
        if (this.servers == null || this.serverSelectionList == null) {
            return;
        }
        TailnetService service = TailnetClientMod.service();
        List<ServerTarget> targets = service.buildServerTargets();
        int sig = computeSignature(targets);
        if (!force && sig == this.tailnet$lastSignature) {
            return;
        }
        this.tailnet$lastSignature = sig;

        // Remove previous TailscaleServerData entries while keeping user's regular servers untouched.
        for (int i = this.servers.size() - 1; i >= 0; i--) {
            ServerData existing = this.servers.get(i);
            if (existing instanceof TailscaleServerData) {
                this.servers.remove(existing);
            }
        }
        for (ServerTarget target : targets) {
            this.servers.add(new TailscaleServerData(target), false);
        }
        this.serverSelectionList.updateOnlineServers(this.servers);
        this.serverSelectionList.pingVisibleServers();
    }

    @Inject(method = "join", at = @At("HEAD"), cancellable = true)
    private void tailnet$joinTailscaleServer(ServerData serverData, CallbackInfo ci) {
        if (!(serverData instanceof TailscaleServerData tsd)) {
            return;
        }
        ci.cancel();
        ServerTarget target = tsd.target();
        if (!target.online() || this.minecraft == null) {
            return;
        }
        try {
            ActiveTunnelSession.Session session = TailnetClientMod.service().openGameTunnel(target);
            ServerAddress localAddr = ServerAddress.parseString("127.0.0.1:" + session.tcpProxy().localPort());
            ServerData connectData = new ServerData(
                    target.displayName(),
                    localAddr.getHost() + ":" + localAddr.getPort(),
                    ServerData.Type.OTHER
            );
            connectData.setResourcePackStatus(TailnetEditServerScreen.toVanillaPackStatus(target.packPolicy()));
            ConnectScreen.startConnecting(this, this.minecraft, localAddr, connectData, false, null);
        } catch (Exception ignored) {
            // Logged by TailnetService.
        }
    }

    @Inject(method = "onSelectedChange", at = @At("RETURN"))
    private void tailnet$onSelectedChange(CallbackInfo ci) {
        TailscaleServerData tsd = this.tailnet$selectedTailscale();
        if (tsd != null) {
            if (this.joinButton != null) this.joinButton.active = tsd.target().online();
            if (this.editButton != null) this.editButton.active = true;
            if (this.deleteButton != null) this.deleteButton.active = false;
        }
    }

    @Inject(method = "lambda$init$3", at = @At("HEAD"), cancellable = true)
    private void tailnet$handleEditTailscaleEntry(Button button, CallbackInfo ci) {
        TailscaleServerData tsd = this.tailnet$selectedTailscale();
        if (tsd != null && this.minecraft != null) {
            this.minecraft.gui.setScreen(new TailnetEditServerScreen(
                    this,
                    tsd.target(),
                    () -> {
                        this.tailnet$lastSignature = 0;
                        this.tailnet$syncServersIntoList(true);
                    }
            ));
            ci.cancel();
        }
    }

    @Unique
    private TailscaleServerData tailnet$selectedTailscale() {
        if (this.serverSelectionList == null) return null;
        ServerSelectionList.Entry selected = this.serverSelectionList.getSelected();
        if (selected instanceof ServerSelectionList.OnlineServerEntry online
                && online.getServerData() instanceof TailscaleServerData tsd) {
            return tsd;
        }
        return null;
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

    @Unique
    private static boolean hasKey(Button btn, String key) {
        return btn.getMessage().getContents() instanceof TranslatableContents tc
                && key.equals(tc.getKey());
    }
}

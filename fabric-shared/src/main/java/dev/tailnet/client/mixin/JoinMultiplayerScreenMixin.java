// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.mixin;

import dev.tailnet.client.TailnetClientMod;
import dev.tailnet.client.gui.TailnetEditServerScreen;
import dev.tailnet.client.gui.TailscaleListAccess;
import dev.tailnet.client.gui.TailscaleServerEntry;
import dev.tailnet.client.gui.TailscaleServersScreen;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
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
 * Integrates Tailscale Servers cleanly into the vanilla Multiplayer screen:
 * - Shrinks Edit, Delete, Refresh, and Back horizontally in the lower row (308px total)
 *   to accommodate the new "Tailscale Servers" button.
 * - Feeds and refreshes the Tailscale section inside ServerSelectionList.
 * - Wires Join and Edit actions for TailscaleServerEntry rows.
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
    private Button joinButton;

    @Shadow
    private Button editButton;

    @Shadow
    private Button deleteButton;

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
        if (this.serverSelectionList instanceof TailscaleListAccess access) {
            access.tailnet$refreshTailscaleServers();
        }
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
    private void tailnet$tickTailscaleList(CallbackInfo ci) {
        tailnet$tickCounter++;
        if (tailnet$tickCounter % 15 == 0 && this.serverSelectionList instanceof TailscaleListAccess access) {
            access.tailnet$refreshTailscaleServers();
        }
    }

    @Inject(method = "onSelectedChange", at = @At("RETURN"))
    private void tailnet$onSelectedChange(CallbackInfo ci) {
        if (this.serverSelectionList == null) return;
        ServerSelectionList.Entry selected = this.serverSelectionList.getSelected();
        if (selected instanceof TailscaleServerEntry entry) {
            if (this.joinButton != null) this.joinButton.active = entry.target().online();
            if (this.editButton != null) this.editButton.active = true;
            if (this.deleteButton != null) this.deleteButton.active = false;
        }
    }

    @Inject(method = "lambda$init$3", at = @At("HEAD"), cancellable = true)
    private void tailnet$handleEditTailscaleEntry(Button button, CallbackInfo ci) {
        if (this.serverSelectionList == null) return;
        ServerSelectionList.Entry selected = this.serverSelectionList.getSelected();
        if (selected instanceof TailscaleServerEntry entry && this.minecraft != null) {
            this.minecraft.gui.setScreen(new TailnetEditServerScreen(
                    this,
                    entry.target(),
                    () -> {
                        if (this.serverSelectionList instanceof TailscaleListAccess access) {
                            access.tailnet$refreshTailscaleServers();
                        }
                    }
            ));
            ci.cancel();
        }
    }

    @Unique
    private static boolean hasKey(Button btn, String key) {
        return btn.getMessage().getContents() instanceof TranslatableContents tc
                && key.equals(tc.getKey());
    }
}

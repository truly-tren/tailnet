// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
import net.minecraft.network.chat.Component;

/**
 * Section divider header inside the Multiplayer screen mirroring {@code LANHeader}.
 */
public final class TailscaleHeaderEntry extends ServerSelectionList.Entry {
    private static final Component TITLE = Component.translatable("tailnet.section.header");
    private final Minecraft minecraft = Minecraft.getInstance();

    @Override
    public void extractContent(GuiGraphicsExtractor graphics, boolean hovered) {
        int centerY = this.getContentY() + this.getContentHeight() / 2 - this.minecraft.font.lineHeight / 2;
        graphics.centeredText(
                this.minecraft.font,
                TITLE,
                this.getContentX() + this.getContentWidth() / 2,
                centerY,
                0xFFFFFFFF
        );
    }

    @Override
    public Component getNarration() {
        return TITLE;
    }

    @Override
    protected boolean matches(ServerSelectionList.Entry other) {
        return other instanceof TailscaleHeaderEntry;
    }

    @Override
    public void join() {
        // Header is non-interactive.
    }
}

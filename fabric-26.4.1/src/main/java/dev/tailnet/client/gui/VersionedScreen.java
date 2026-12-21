// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Minecraft 26.4.x adapter for Screen#extractRenderState(GuiGraphicsExtractor).
 */
public abstract class VersionedScreen extends Screen {
    protected VersionedScreen(Component title) {
        super(title);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        super.extractRenderState(graphics);
        this.renderTailnet(graphics, graphics.mouseX(), graphics.mouseY());
    }

    protected abstract void renderTailnet(GuiGraphicsExtractor graphics, int mouseX, int mouseY);
}

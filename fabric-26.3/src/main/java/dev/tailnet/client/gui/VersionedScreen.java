// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Minecraft 26.3 adapter for Screen#extractRenderState(GuiGraphicsExtractor, int, int, float).
 */
public abstract class VersionedScreen extends Screen {
    protected VersionedScreen(Component title) {
        super(title);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
        this.renderTailnet(graphics, mouseX, mouseY);
    }

    protected abstract void renderTailnet(GuiGraphicsExtractor graphics, int mouseX, int mouseY);
}

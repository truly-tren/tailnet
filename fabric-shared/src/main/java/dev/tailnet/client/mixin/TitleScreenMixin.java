// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.mixin;

import dev.tailnet.client.gui.TailnetScreen;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Splits the vanilla Multiplayer row cleanly into [ Multiplayer ][ Tailnet ].
 * Leaves Multiplayer itself and the vanilla Multiplayer screen completely untouched.
 */
@Mixin(TitleScreen.class)
public abstract class TitleScreenMixin extends Screen {
    private static final String MULTIPLAYER_KEY = "menu.multiplayer";
    private static final String TAILNET_KEY = "tailnet.title.button";
    private static final int SPLIT_GAP = 4;

    protected TitleScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init", at = @At("RETURN"))
    private void tailnet$splitMultiplayerButton(CallbackInfo ci) {
        Button multiplayer = null;
        for (GuiEventListener child : this.children()) {
            if (child instanceof Button btn && hasTranslationKey(btn, TAILNET_KEY)) {
                return; // Already added for this init pass.
            }
            if (multiplayer == null && child instanceof Button btn && hasTranslationKey(btn, MULTIPLAYER_KEY)) {
                multiplayer = btn;
            }
        }
        if (multiplayer == null) {
            return;
        }

        int x = multiplayer.getX();
        int y = multiplayer.getY();
        int fullWidth = multiplayer.getWidth();
        int height = multiplayer.getHeight();
        if (fullWidth < 60) {
            return;
        }

        int leftWidth = (fullWidth - SPLIT_GAP) / 2;
        int rightWidth = fullWidth - SPLIT_GAP - leftWidth;

        multiplayer.setWidth(leftWidth);

        Button tailnetButton = Button.builder(
                        Component.translatable(TAILNET_KEY),
                        button -> {
                            if (this.minecraft != null) {
                                this.minecraft.gui.setScreen(new TailnetScreen(this));
                            }
                        })
                .bounds(x + leftWidth + SPLIT_GAP, y, rightWidth, height)
                .build();

        tailnetButton.active = multiplayer.active;
        this.addRenderableWidget(tailnetButton);
    }

    private static boolean hasTranslationKey(Button btn, String key) {
        return btn.getMessage().getContents() instanceof TranslatableContents tc
                && key.equals(tc.getKey());
    }
}

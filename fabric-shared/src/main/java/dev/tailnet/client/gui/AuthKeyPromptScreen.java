// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.gui;

import dev.tailnet.client.TailnetClientMod;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Optional auth-key login modal (browser OAuth remains preferred).
 */
public final class AuthKeyPromptScreen extends VersionedScreen {
    private final Screen parent;
    private EditBox keyBox;
    private boolean saveToProfile = false;
    private String error = "";

    public AuthKeyPromptScreen(Screen parent) {
        super(Component.translatable("tailnet.authkey.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        int centerX = this.width / 2;
        int y = this.height / 2 - 28;

        keyBox = new EditBox(this.font, centerX - 130, y, 260, 20, Component.literal("Auth Key"));
        keyBox.setMaxLength(256);
        keyBox.setHint(Component.literal("tskey-auth-..."));
        this.addRenderableWidget(keyBox);

        this.addRenderableWidget(Button.builder(
                        Component.literal("Save key in profile: " + (saveToProfile ? "ON" : "OFF")),
                        b -> {
                            saveToProfile = !saveToProfile;
                            b.setMessage(Component.literal("Save key in profile: " + (saveToProfile ? "ON" : "OFF")));
                        })
                .bounds(centerX - 130, y + 28, 260, 20)
                .build());

        this.addRenderableWidget(Button.builder(Component.literal("Sign In"), b -> {
                    String key = keyBox.getValue().trim();
                    if (key.isEmpty()) {
                        error = "Paste a Tailscale auth key first.";
                        return;
                    }
                    TailnetClientMod.service().submitAuthKeyAsync(key, saveToProfile);
                    onClose();
                })
                .bounds(centerX - 130, y + 56, 126, 20)
                .build());

        this.addRenderableWidget(Button.builder(Component.literal("Cancel"), b -> onClose())
                .bounds(centerX + 4, y + 56, 126, 20)
                .build());
    }

    @Override
    protected void renderTailnet(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        int centerX = this.width / 2;
        int y = this.height / 2 - 28;
        graphics.centeredText(this.font, this.title, centerX, 20, 0xFFFFFFFF);
        graphics.centeredText(this.font, "Browser OAuth is recommended unless you use tagged auth keys.",
                centerX, y - 22, 0xFFAAAAAA);
        if (!error.isEmpty()) {
            graphics.centeredText(this.font, error, centerX, y + 84, 0xFFFF5555);
        }
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }
}

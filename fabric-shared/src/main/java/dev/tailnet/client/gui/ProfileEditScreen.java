// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.gui;

import dev.tailnet.client.TailnetClientMod;
import dev.tailnet.core.TailnetService;
import dev.tailnet.core.config.TailnetProfile;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Form to create or edit a Tailnet account profile (label, node hostname,
 * optional Headscale Control URL, optional Auth Key, auto-reconnect).
 */
public final class ProfileEditScreen extends VersionedScreen {
    private final Screen parent;
    private final TailnetProfile profile;
    private final boolean isNew;

    private EditBox labelBox;
    private EditBox hostBox;
    private EditBox controlUrlBox;
    private EditBox authKeyBox;
    private boolean autoReconnect;

    public ProfileEditScreen(Screen parent, TailnetProfile profile, boolean isNew) {
        super(Component.translatable("tailnet.profile.edit.title"));
        this.parent = parent;
        this.profile = profile;
        this.isNew = isNew;
        this.autoReconnect = profile.isAutoReconnect();
    }

    @Override
    protected void init() {
        int centerX = this.width / 2;
        int y = 48;

        labelBox = new EditBox(this.font, centerX - 130, y, 260, 20, Component.literal("Profile label"));
        labelBox.setMaxLength(48);
        labelBox.setValue(profile.getLabel());
        this.addRenderableWidget(labelBox);

        hostBox = new EditBox(this.font, centerX - 130, y + 36, 260, 20, Component.literal("Device hostname"));
        hostBox.setMaxLength(63);
        hostBox.setValue(profile.getHostname());
        this.addRenderableWidget(hostBox);

        controlUrlBox = new EditBox(this.font, centerX - 130, y + 72, 260, 20, Component.literal("Control URL"));
        controlUrlBox.setMaxLength(200);
        controlUrlBox.setHint(Component.literal("Blank = Tailscale (or Headscale URL)"));
        controlUrlBox.setValue(profile.getControlUrl());
        this.addRenderableWidget(controlUrlBox);

        authKeyBox = new EditBox(this.font, centerX - 130, y + 108, 260, 20, Component.literal("Auth Key"));
        authKeyBox.setMaxLength(256);
        authKeyBox.setHint(Component.literal(profile.hasAuthKey() ? "(saved - leave blank to keep)" : "Optional; OAuth preferred"));
        this.addRenderableWidget(authKeyBox);

        this.addRenderableWidget(Button.builder(
                        Component.literal("Auto-reconnect: " + (autoReconnect ? "ON" : "OFF")),
                        b -> {
                            autoReconnect = !autoReconnect;
                            b.setMessage(Component.literal("Auto-reconnect: " + (autoReconnect ? "ON" : "OFF")));
                        })
                .bounds(centerX - 130, y + 136, 260, 20)
                .build());

        this.addRenderableWidget(Button.builder(Component.literal("Save"), b -> saveAndClose())
                .bounds(centerX - 130, y + 164, 126, 20)
                .build());
        this.addRenderableWidget(Button.builder(Component.literal("Cancel"), b -> onClose())
                .bounds(centerX + 4, y + 164, 126, 20)
                .build());
    }

    private void saveAndClose() {
        TailnetService service = TailnetClientMod.service();
        profile.setLabel(labelBox.getValue());
        profile.setHostname(hostBox.getValue());
        profile.setControlUrl(controlUrlBox.getValue());
        String newKey = authKeyBox.getValue().trim();
        if (!newKey.isEmpty()) {
            profile.setAuthKey(newKey);
        }
        profile.setAutoReconnect(autoReconnect);

        if (isNew) {
            service.getConfig().getProfiles().add(profile);
        }
        service.saveConfig();
        if (profile.getId().equals(service.getConfig().getActiveProfileId())) {
            service.connectActiveProfileAsync();
        }
        onClose();
    }

    @Override
    protected void renderTailnet(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        int centerX = this.width / 2;
        int y = 48;
        graphics.centeredText(this.font, this.title, centerX, 16, 0xFFFFFFFF);
        graphics.text(this.font, "Profile name", centerX - 130, y - 10, 0xFFAAAAAA);
        graphics.text(this.font, "Node hostname on tailnet", centerX - 130, y + 26, 0xFFAAAAAA);
        graphics.text(this.font, "Advanced: Control URL (Headscale)", centerX - 130, y + 62, 0xFFAAAAAA);
        graphics.text(this.font, "Optional auth key (leave blank for OAuth)", centerX - 130, y + 98, 0xFFAAAAAA);
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }
}

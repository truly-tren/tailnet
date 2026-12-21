// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.gui;

import dev.tailnet.client.TailnetClientMod;
import dev.tailnet.core.TailnetService;
import dev.tailnet.core.config.TailnetConfig;
import dev.tailnet.core.config.TailnetProfile;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * Mod Menu & Tailnet Settings screen for managing multiple accounts/profiles
 * (one active profile at a time), auth/logout, and optional external helper path.
 */
public final class TailnetSettingsScreen extends VersionedScreen {
    private static final int PROFILES_PER_PAGE = 4;

    private final Screen parent;
    private final TailnetService service;
    private EditBox externalHelperBox;
    private int page = 0;

    public TailnetSettingsScreen(Screen parent) {
        super(Component.translatable("tailnet.settings.title"));
        this.parent = parent;
        this.service = TailnetClientMod.service();
    }

    @Override
    protected void init() {
        this.clearWidgets();
        TailnetConfig cfg = service.getConfig();
        List<TailnetProfile> profiles = cfg.getProfiles();
        String activeId = cfg.getActiveProfileId();

        int centerX = this.width / 2;
        int panelW = Math.min(380, this.width - 28);
        int left = centerX - panelW / 2;
        int right = left + panelW;

        int maxPage = Math.max(0, (profiles.size() - 1) / PROFILES_PER_PAGE);
        if (page > maxPage) page = maxPage;

        int start = page * PROFILES_PER_PAGE;
        int end = Math.min(profiles.size(), start + PROFILES_PER_PAGE);
        int rowY = 40;

        for (int i = start; i < end; i++) {
            TailnetProfile p = profiles.get(i);
            boolean active = p.getId().equals(activeId);

            Button useBtn = Button.builder(Component.literal(active ? "Active" : "Switch"), b -> {
                        service.switchProfile(p.getId());
                        rebuildSafe();
                    })
                    .bounds(right - 140, rowY, 50, 20)
                    .build();
            useBtn.active = !active;
            this.addRenderableWidget(useBtn);

            this.addRenderableWidget(Button.builder(Component.literal("Edit"), b -> {
                        if (this.minecraft != null) {
                            this.minecraft.gui.setScreen(new ProfileEditScreen(this, p, false));
                        }
                    })
                    .bounds(right - 86, rowY, 40, 20)
                    .build());

            Button delBtn = Button.builder(Component.literal("Del"), b -> {
                        if (profiles.size() <= 1) return;
                        profiles.remove(p);
                        if (p.getId().equals(cfg.getActiveProfileId())) {
                            service.switchProfile(profiles.get(0).getId());
                        } else {
                            service.saveConfig();
                        }
                        rebuildSafe();
                    })
                    .bounds(right - 42, rowY, 42, 20)
                    .build();
            delBtn.active = profiles.size() > 1;
            this.addRenderableWidget(delBtn);

            rowY += 23;
        }

        int controlsY = 136;
        this.addRenderableWidget(Button.builder(Component.literal("+ Add Profile"), b -> {
                    if (this.minecraft != null) {
                        TailnetProfile fresh = new TailnetProfile(
                                null, "Account " + (profiles.size() + 1),
                                "minecraft-tailnet", "", "", true
                        );
                        this.minecraft.gui.setScreen(new ProfileEditScreen(this, fresh, true));
                    }
                })
                .bounds(left, controlsY, 100, 20)
                .build());

        this.addRenderableWidget(Button.builder(Component.literal("Log out active"), b -> service.logoutAsync())
                .bounds(left + 106, controlsY, 106, 20)
                .build());

        if (maxPage > 0) {
            Button prev = Button.builder(Component.literal("<"), b -> {
                        if (page > 0) {
                            page--;
                            rebuildSafe();
                        }
                    })
                    .bounds(right - 52, controlsY, 24, 20)
                    .build();
            prev.active = page > 0;
            this.addRenderableWidget(prev);

            Button next = Button.builder(Component.literal(">"), b -> {
                        if (page < maxPage) {
                            page++;
                            rebuildSafe();
                        }
                    })
                    .bounds(right - 24, controlsY, 24, 20)
                    .build();
            next.active = page < maxPage;
            this.addRenderableWidget(next);
        }

        externalHelperBox = new EditBox(this.font, left, controlsY + 34, panelW, 20,
                Component.literal("External helper path"));
        externalHelperBox.setMaxLength(260);
        externalHelperBox.setHint(Component.literal("Optional: custom tailnet-helper binary (for other CPU arch)"));
        externalHelperBox.setValue(cfg.getExternalHelperPath());
        this.addRenderableWidget(externalHelperBox);

        this.addRenderableWidget(Button.builder(Component.literal("Save & Done"), b -> {
                    cfg.setExternalHelperPath(externalHelperBox.getValue());
                    service.saveConfig();
                    onClose();
                })
                .bounds(centerX - 64, this.height - 26, 128, 20)
                .build());
    }

    private void rebuildSafe() {
        init();
    }

    @Override
    protected void renderTailnet(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        TailnetConfig cfg = service.getConfig();
        List<TailnetProfile> profiles = cfg.getProfiles();
        String activeId = cfg.getActiveProfileId();

        int centerX = this.width / 2;
        int panelW = Math.min(380, this.width - 28);
        int left = centerX - panelW / 2;

        graphics.centeredText(this.font, this.title, centerX, 14, 0xFFFFFFFF);
        graphics.text(this.font, "Accounts / Profiles (one active at a time):", left, 28, 0xFFAAAAAA);

        int start = page * PROFILES_PER_PAGE;
        int end = Math.min(profiles.size(), start + PROFILES_PER_PAGE);
        int rowY = 40;
        for (int i = start; i < end; i++) {
            TailnetProfile p = profiles.get(i);
            boolean active = p.getId().equals(activeId);
            String label = p.getLabel() + " (" + p.getHostname() + ")";
            if (label.length() > 34) label = label.substring(0, 31) + "...";
            graphics.text(this.font, label, left, rowY + 6, active ? 0xFF55FF55 : 0xFFFFFFFF);
            rowY += 23;
        }

        graphics.text(this.font, "Advanced: external helper binary path (optional)", left, 160, 0xFFAAAAAA);
        graphics.centeredText(this.font,
                "Tip: disable key expiry in Tailscale Admin Console to prevent 180-day re-logins.",
                centerX, this.height - 40, 0xFF888888);
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }
}

// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.gui;

import dev.tailnet.client.TailnetClientMod;
import dev.tailnet.core.TailnetService;
import dev.tailnet.core.TailnetService.HiddenDevice;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * Vanilla-styled screen showing devices hidden from the Multiplayer Tailscale section
 * and allowing the player to restore them.
 */
public final class HiddenDevicesScreen extends VersionedScreen {
    private static final int ROWS_PER_PAGE = 6;

    private final Screen parent;
    private final TailnetService service;
    private List<HiddenDevice> devices = List.of();
    private int page = 0;

    public HiddenDevicesScreen(Screen parent) {
        super(Component.translatable("tailnet.hidden.title"));
        this.parent = parent;
        this.service = TailnetClientMod.service();
    }

    @Override
    protected void init() {
        this.clearWidgets();
        this.devices = service.buildHiddenDevices();

        int centerX = this.width / 2;
        int panelW = Math.min(340, this.width - 28);
        int left = centerX - panelW / 2;
        int right = left + panelW;

        int maxPage = Math.max(0, (devices.size() - 1) / ROWS_PER_PAGE);
        if (page > maxPage) page = maxPage;

        int start = page * ROWS_PER_PAGE;
        int end = Math.min(devices.size(), start + ROWS_PER_PAGE);
        int rowY = 44;

        for (int i = start; i < end; i++) {
            HiddenDevice dev = devices.get(i);
            this.addRenderableWidget(Button.builder(Component.literal("Unhide"), b -> {
                        service.setNodeHidden(dev.profileId(), dev.nodeId(), false);
                        init();
                    })
                    .bounds(right - 64, rowY, 64, 20)
                    .build());
            rowY += 24;
        }

        if (maxPage > 0) {
            Button prev = Button.builder(Component.literal("<"), b -> {
                        if (page > 0) {
                            page--;
                            init();
                        }
                    })
                    .bounds(centerX - 104, this.height - 52, 24, 20)
                    .build();
            prev.active = page > 0;
            this.addRenderableWidget(prev);

            Button next = Button.builder(Component.literal(">"), b -> {
                        if (page < maxPage) {
                            page++;
                            init();
                        }
                    })
                    .bounds(centerX + 80, this.height - 52, 24, 20)
                    .build();
            next.active = page < maxPage;
            this.addRenderableWidget(next);
        }

        this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose())
                .bounds(centerX - 100, this.height - 28, 200, 20)
                .build());
    }

    @Override
    protected void renderTailnet(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        int centerX = this.width / 2;
        int panelW = Math.min(340, this.width - 28);
        int left = centerX - panelW / 2;

        graphics.centeredText(this.font, this.title, centerX, 16, 0xFFFFFFFF);

        if (devices.isEmpty()) {
            graphics.centeredText(this.font, "No hidden devices.", centerX, this.height / 2 - 8, 0xFFAAAAAA);
            return;
        }

        int maxPage = Math.max(0, (devices.size() - 1) / ROWS_PER_PAGE);
        int start = page * ROWS_PER_PAGE;
        int end = Math.min(devices.size(), start + ROWS_PER_PAGE);
        int rowY = 44;

        for (int i = start; i < end; i++) {
            HiddenDevice dev = devices.get(i);
            String title = dev.host();
            if (!dev.label().equalsIgnoreCase(dev.host()) && !dev.label().isBlank()) {
                title = dev.host() + " (" + dev.label() + ")";
            }
            int color = dev.online() ? 0xFFFFFFFF : 0xFFAAAAAA;
            graphics.text(this.font, title, left, rowY + 6, color);
            rowY += 24;
        }

        if (maxPage > 0) {
            graphics.centeredText(this.font, (page + 1) + " / " + (maxPage + 1), centerX, this.height - 46, 0xFFAAAAAA);
        }
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }
}

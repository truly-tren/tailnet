// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.gui;

import dev.tailnet.client.TailnetClientMod;
import dev.tailnet.core.TailnetService;
import dev.tailnet.core.TailnetService.ServerTarget;
import dev.tailnet.core.config.ServerOverride;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * Vanilla ManageServerScreen-style editor for a Tailscale server entry:
 * editable display name (defaults to IPv4), read-only Tailscale address,
 * Server Resource Packs cycle button (Prompt / Enabled / Disabled),
 * and Hide Device button.
 */
public final class TailnetEditServerScreen extends VersionedScreen {
    private final Screen parent;
    private final ServerTarget target;
    private final Runnable onSaved;

    private EditBox nameBox;
    private ServerData.ServerPackStatus packStatus;

    public TailnetEditServerScreen(Screen parent, ServerTarget target, Runnable onSaved) {
        super(Component.translatable("tailnet.edit.title"));
        this.parent = parent;
        this.target = target;
        this.onSaved = onSaved;
        this.packStatus = toVanillaPackStatus(target.packPolicy());
    }

    @Override
    protected void init() {
        int centerX = this.width / 2;

        nameBox = new EditBox(this.font, centerX - 100, 66, 200, 20, Component.translatable("manageServer.enterName"));
        nameBox.setMaxLength(128);
        nameBox.setValue(target.displayName());
        this.addRenderableWidget(nameBox);

        EditBox ipBox = new EditBox(this.font, centerX - 100, 106, 200, 20, Component.translatable("manageServer.enterIp"));
        ipBox.setMaxLength(128);
        ipBox.setValue(target.addressWithPort());
        ipBox.setEditable(false);
        ipBox.active = false;
        this.addRenderableWidget(ipBox);

        this.addRenderableWidget(CycleButton.builder(ServerData.ServerPackStatus::getName, packStatus)
                .withValues(ServerData.ServerPackStatus.values())
                .create(centerX - 100, 134, 200, 20,
                        Component.translatable("manageServer.resourcePack"),
                        (btn, value) -> packStatus = value));

        this.addRenderableWidget(Button.builder(Component.literal("Hide Device"), b -> {
                    TailnetService svc = TailnetClientMod.service();
                    svc.setNodeHidden(target.profileId(), target.nodeId(), true);
                    if (onSaved != null) onSaved.run();
                    onClose();
                })
                .bounds(centerX - 100, 160, 200, 20)
                .build());

        this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> {
                    TailnetService svc = TailnetClientMod.service();
                    String name = nameBox.getValue().trim();
                    if (name.equals(target.addressWithPort())) {
                        name = "";
                    }
                    svc.saveServerOverride(
                            target.profileId(),
                            target.nodeId(),
                            target.port(),
                            name,
                            fromVanillaPackStatus(packStatus)
                    );
                    if (onSaved != null) onSaved.run();
                    onClose();
                })
                .bounds(centerX - 100, this.height / 4 + 120 + 18, 200, 20)
                .build());

        this.addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
                .bounds(centerX - 100, this.height / 4 + 144 + 18, 200, 20)
                .build());
    }

    @Override
    protected void setInitialFocus() {
        this.setInitialFocus(this.nameBox);
    }

    @Override
    protected void renderTailnet(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        int centerX = this.width / 2;
        graphics.centeredText(this.font, this.title, centerX, 17, 0xFFFFFFFF);
        graphics.text(this.font, Component.translatable("manageServer.enterName"), centerX - 100 + 1, 53, 0xFFA0A0A0);
        graphics.text(this.font, Component.translatable("manageServer.enterIp"), centerX - 100 + 1, 94, 0xFFA0A0A0);
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }

    public static ServerData.ServerPackStatus toVanillaPackStatus(ServerOverride.PackPolicy policy) {
        return switch (policy) {
            case ENABLED -> ServerData.ServerPackStatus.ENABLED;
            case DISABLED -> ServerData.ServerPackStatus.DISABLED;
            default -> ServerData.ServerPackStatus.PROMPT;
        };
    }

    public static ServerOverride.PackPolicy fromVanillaPackStatus(ServerData.ServerPackStatus status) {
        return switch (status) {
            case ENABLED -> ServerOverride.PackPolicy.ENABLED;
            case DISABLED -> ServerOverride.PackPolicy.DISABLED;
            default -> ServerOverride.PackPolicy.PROMPT;
        };
    }
}

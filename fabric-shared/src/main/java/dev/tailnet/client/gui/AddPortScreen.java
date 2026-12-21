// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.gui;

import dev.tailnet.client.TailnetClientMod;
import dev.tailnet.core.TailnetService;
import dev.tailnet.core.config.SavedDevice;
import dev.tailnet.core.ipc.TailnetStatus.PeerInfo;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * Lets the player attach a custom Minecraft TCP port to an existing tailnet peer
 * or add a device manually (supports multiple devices and multiple ports per device).
 */
public final class AddPortScreen extends VersionedScreen {
    private final Screen parent;
    private final TailnetService service;

    private EditBox hostBox;
    private EditBox labelBox;
    private EditBox portBox;
    private String selectedNodeId = "";
    private int peerIndex = -1;
    private String error = "";

    public AddPortScreen(Screen parent) {
        super(Component.translatable("tailnet.add_port.title"));
        this.parent = parent;
        this.service = TailnetClientMod.service();
    }

    @Override
    protected void init() {
        int centerX = this.width / 2;
        int y = this.height / 2 - 58;
        List<PeerInfo> peers = service.getPeers();

        if (!peers.isEmpty()) {
            this.addRenderableWidget(Button.builder(Component.literal("Pick Tailnet Device"), b -> {
                        peerIndex = (peerIndex + 1) % peers.size();
                        PeerInfo p = peers.get(peerIndex);
                        selectedNodeId = p.id();
                        hostBox.setValue(p.preferredAddress());
                        labelBox.setValue(p.displayName());
                        error = "";
                    })
                    .bounds(centerX - 110, y - 26, 220, 20)
                    .build());
        }

        labelBox = new EditBox(this.font, centerX - 110, y + 6, 220, 20, Component.literal("Label"));
        labelBox.setMaxLength(48);
        labelBox.setHint(Component.literal("e.g. Friend SMP"));
        this.addRenderableWidget(labelBox);

        hostBox = new EditBox(this.font, centerX - 110, y + 40, 220, 20, Component.literal("Tailscale IP or MagicDNS"));
        hostBox.setMaxLength(128);
        hostBox.setHint(Component.literal("100.x.y.z or host.tailnet.ts.net"));
        this.addRenderableWidget(hostBox);

        portBox = new EditBox(this.font, centerX - 110, y + 74, 220, 20, Component.literal("Port"));
        portBox.setMaxLength(5);
        portBox.setValue(String.valueOf(SavedDevice.DEFAULT_PORT));
        this.addRenderableWidget(portBox);

        this.addRenderableWidget(Button.builder(Component.literal("Save Port"), b -> onSave())
                .bounds(centerX - 110, y + 106, 106, 20)
                .build());
        this.addRenderableWidget(Button.builder(Component.literal("Cancel"), b -> onClose())
                .bounds(centerX + 4, y + 106, 106, 20)
                .build());
    }

    private void onSave() {
        String host = hostBox.getValue().trim();
        if (host.isEmpty()) {
            error = "Host / Tailscale IP is required.";
            return;
        }
        int port;
        try {
            port = Integer.parseInt(portBox.getValue().trim());
        } catch (NumberFormatException e) {
            error = "Port must be a number between 1 and 65535.";
            return;
        }
        if (!SavedDevice.isValidPort(port)) {
            error = "Port must be between 1 and 65535.";
            return;
        }

        // Match an existing live peer if user typed its IP or DNS manually.
        String nodeId = selectedNodeId;
        if (nodeId.isEmpty()) {
            for (PeerInfo p : service.getPeers()) {
                if (host.equalsIgnoreCase(p.preferredAddress())
                        || host.equalsIgnoreCase(p.dnsName())
                        || host.equalsIgnoreCase(p.hostName())) {
                    nodeId = p.id();
                    break;
                }
            }
        }
        String label = labelBox.getValue().trim();
        service.addOrSavePort(nodeId, label.isEmpty() ? host : label, host, port);
        onClose();
    }

    @Override
    protected void renderTailnet(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        int centerX = this.width / 2;
        int y = this.height / 2 - 58;
        graphics.centeredText(this.font, this.title, centerX, 20, 0xFFFFFFFF);
        graphics.text(this.font, "Device label", centerX - 110, y - 4, 0xFFAAAAAA);
        graphics.text(this.font, "Tailscale IP or MagicDNS", centerX - 110, y + 30, 0xFFAAAAAA);
        graphics.text(this.font, "Server TCP port (default 25565)", centerX - 110, y + 64, 0xFFAAAAAA);
        if (!error.isEmpty()) {
            graphics.centeredText(this.font, error, centerX, y + 132, 0xFFFF5555);
        }
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }
}

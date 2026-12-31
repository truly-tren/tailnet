// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.gui;

import dev.tailnet.client.TailnetClientMod;
import dev.tailnet.core.TailnetService;
import dev.tailnet.core.ipc.TailnetStatus.NodeState;
import dev.tailnet.core.ipc.TailnetStatus.Snapshot;
import dev.tailnet.core.platform.BrowserLauncher;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * Vanilla-styled Tailscale Servers menu opened from the Multiplayer screen.
 * Provides Enter Auth Key prompt, Browser Login button, Profiles, Hidden Devices,
 * custom port adding, and logout/connect controls.
 */
public final class TailscaleServersScreen extends VersionedScreen {
    private final Screen parent;
    private final TailnetService service;

    private EditBox authKeyBox;
    private NodeState renderedState;
    private boolean renderedHasAuthUrl;
    private String notice = "";

    public TailscaleServersScreen(Screen parent) {
        super(Component.translatable("tailnet.screen.title"));
        this.parent = parent;
        this.service = TailnetClientMod.service();
    }

    @Override
    protected void init() {
        this.clearWidgets();
        Snapshot snap = service.getSnapshot();
        this.renderedState = snap.state();
        this.renderedHasAuthUrl = !service.getLastAuthUrl().isBlank();

        int centerX = this.width / 2;
        int panelW = 240;
        int left = centerX - panelW / 2;
        int y = Math.max(58, this.height / 2 - 64);

        if (snap.needsAuth() || snap.state() == NodeState.DISCONNECTED || snap.state() == NodeState.STOPPED || snap.state() == NodeState.ERROR) {
            authKeyBox = new EditBox(this.font, left, y, panelW, 20, Component.translatable("tailnet.authkey.title"));
            authKeyBox.setMaxLength(256);
            authKeyBox.setHint(Component.literal("tskey-auth-..."));
            this.addRenderableWidget(authKeyBox);

            this.addRenderableWidget(Button.builder(Component.literal("Submit Auth Key"), b -> {
                        String key = authKeyBox.getValue().trim();
                        if (key.isEmpty()) {
                            notice = "Paste a Tailscale auth key first.";
                            return;
                        }
                        authKeyBox.setValue("");
                        notice = "Signing in with auth key...";
                        service.submitAuthKeyAsync(key, false);
                    })
                    .bounds(left, y + 24, 118, 20)
                    .build());

            this.addRenderableWidget(Button.builder(Component.literal("Browser Login"), b -> {
                        notice = "Opening browser sign-in...";
                        service.startBrowserLoginAsync(true);
                    })
                    .bounds(left + 122, y + 24, 118, 20)
                    .build());

            if (!service.getLastAuthUrl().isBlank()) {
                this.addRenderableWidget(Button.builder(Component.literal("Copy Login URL"), b -> {
                            boolean ok = BrowserLauncher.copyText(service.getLastAuthUrl());
                            notice = ok ? "Login URL copied." : "Could not copy URL.";
                        })
                        .bounds(left, y + 48, panelW, 20)
                        .build());
            } else {
                this.addRenderableWidget(Button.builder(Component.literal("Connect"), b -> {
                            notice = "Starting Tailscale...";
                            service.connectActiveProfileAsync();
                        })
                        .bounds(left, y + 48, panelW, 20)
                        .build());
            }
            y += 76;
        } else if (snap.isRunning()) {
            this.addRenderableWidget(Button.builder(Component.literal("Refresh Servers"), b -> {
                        notice = "Refreshing Tailscale peers...";
                        service.refreshStatusAndPingAsync();
                    })
                    .bounds(left, y, 118, 20)
                    .build());
            this.addRenderableWidget(Button.builder(Component.literal("Add Port..."), b -> {
                        if (this.minecraft != null) {
                            this.minecraft.gui.setScreen(new AddPortScreen(this));
                        }
                    })
                    .bounds(left + 122, y, 118, 20)
                    .build());
            this.addRenderableWidget(Button.builder(Component.literal("Log Out"), b -> {
                        notice = "Logging out...";
                        service.logoutAsync();
                    })
                    .bounds(left, y + 24, panelW, 20)
                    .build());
            y += 52;
        } else {
            // STARTING, NEEDS_MACHINE_AUTH, LOCKED
            this.addRenderableWidget(Button.builder(Component.literal("Browser Login"), b -> {
                        notice = "Opening browser sign-in...";
                        service.startBrowserLoginAsync(true);
                    })
                    .bounds(left, y, 118, 20)
                    .build());
            this.addRenderableWidget(Button.builder(Component.literal("Enter Auth Key..."), b -> {
                        if (this.minecraft != null) {
                            this.minecraft.gui.setScreen(new AuthKeyPromptScreen(this));
                        }
                    })
                    .bounds(left + 122, y, 118, 20)
                    .build());
            y += 28;
        }

        int hiddenCount = service.buildHiddenDevices().size();
        String hiddenLabel = hiddenCount > 0
                ? "Hidden Devices (" + hiddenCount + ")..."
                : "Hidden Devices...";
        this.addRenderableWidget(Button.builder(Component.literal("Profiles..."), b -> {
                    if (this.minecraft != null) {
                        this.minecraft.gui.setScreen(new TailnetSettingsScreen(this));
                    }
                })
                .bounds(left, y, 118, 20)
                .build());
        this.addRenderableWidget(Button.builder(Component.literal(hiddenLabel), b -> {
                    if (this.minecraft != null) {
                        this.minecraft.gui.setScreen(new HiddenDevicesScreen(this));
                    }
                })
                .bounds(left + 122, y, 118, 20)
                .build());

        this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose())
                .bounds(centerX - 100, this.height - 28, 200, 20)
                .build());
    }

    @Override
    public void tick() {
        Snapshot snap = service.getSnapshot();
        boolean hasUrl = !service.getLastAuthUrl().isBlank();
        if (snap.state() != renderedState || hasUrl != renderedHasAuthUrl) {
            init();
        }
    }

    @Override
    protected void renderTailnet(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        Snapshot snap = service.getSnapshot();
        int centerX = this.width / 2;

        graphics.centeredText(this.font, this.title, centerX, 16, 0xFFFFFFFF);

        String profileName = service.getConfig().getActiveProfile().getLabel();
        String stateText = switch (snap.state()) {
            case RUNNING -> "Connected" + (service.getSelfAddress().isBlank() ? "" : " (" + service.getSelfAddress() + ")");
            case STARTING -> "Connecting...";
            case NEEDS_LOGIN -> "Sign in required";
            case EXPIRED -> "Key expired - sign in again";
            case NEEDS_MACHINE_AUTH -> "Awaiting device approval";
            case LOCKED -> "Profile in use by another window";
            case ERROR -> "Error";
            default -> "Disconnected";
        };
        int stateColor = switch (snap.state()) {
            case RUNNING -> 0xFF55FF55;
            case STARTING -> 0xFF55FFFF;
            case NEEDS_LOGIN, EXPIRED, NEEDS_MACHINE_AUTH -> 0xFFFFAA00;
            case LOCKED, ERROR -> 0xFFFF5555;
            default -> 0xFFAAAAAA;
        };
        graphics.centeredText(this.font, profileName + " - " + stateText, centerX, 30, stateColor);

        if (authKeyBox != null) {
            graphics.text(this.font, "Enter Auth Key", centerX - 120, authKeyBox.getY() - 10, 0xFFA0A0A0);
        }

        if (!notice.isBlank()) {
            graphics.centeredText(this.font, notice, centerX, this.height - 44, 0xFFAAAAAA);
        } else if (snap.state() == NodeState.ERROR && snap.errorMessage() != null && !snap.errorMessage().isBlank()) {
            graphics.centeredText(this.font, snap.errorMessage(), centerX, this.height - 44, 0xFFFF5555);
        }
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }
}

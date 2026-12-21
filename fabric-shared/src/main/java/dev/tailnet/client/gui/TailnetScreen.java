// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.gui;

import dev.tailnet.client.TailnetClientMod;
import dev.tailnet.core.TailnetService;
import dev.tailnet.core.TailnetService.ServerTarget;
import dev.tailnet.core.ipc.TailnetStatus.NodeState;
import dev.tailnet.core.ipc.TailnetStatus.Snapshot;
import dev.tailnet.core.platform.BrowserLauncher;
import dev.tailnet.core.proxy.ActiveTunnelSession;
import dev.tailnet.core.slp.MinecraftSlpPinger.PingResult;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * Main Tailnet menu accessible next to Multiplayer on the Title Screen.
 * Shows live tailnet peers (default port 25565) plus user-saved custom ports per device,
 * handles OAuth/auth-key login & key-expiry gracefully, and uses paged standard widgets
 * so behavior stays identical across Minecraft 26.3 and 26.4.1.
 */
public final class TailnetScreen extends VersionedScreen {
    private static final int ROWS_PER_PAGE = 5;
    private static final int ROW_HEIGHT = 28;
    private static final int COLOR_WHITE = 0xFFFFFFFF;
    private static final int COLOR_MUTED = 0xFFAAAAAA;
    private static final int COLOR_GREEN = 0xFF55FF55;
    private static final int COLOR_AMBER = 0xFFFFAA00;
    private static final int COLOR_RED = 0xFFFF5555;
    private static final int COLOR_CYAN = 0xFF55FFFF;
    private static final int COLOR_DIVIDER = 0x44FFFFFF;

    private final Screen parent;
    private final TailnetService service;

    private List<ServerTarget> targets = List.of();
    private NodeState renderedState;
    private int renderedTargetSignature;
    private boolean renderedHasAuthUrl;
    private int page = 0;
    private String notice = "";
    private int tickCounter = 0;

    public TailnetScreen(Screen parent) {
        super(Component.translatable("tailnet.screen.title"));
        this.parent = parent;
        this.service = TailnetClientMod.service();
    }

    @Override
    protected void init() {
        // Close any leftover proxy if we returned here after a failed connection.
        if (this.minecraft != null && this.minecraft.level == null && ActiveTunnelSession.current() != null) {
            ActiveTunnelSession.clear();
        }
        rebuild();
    }

    private void rebuild() {
        this.clearWidgets();

        Snapshot snap = service.getSnapshot();
        this.renderedState = snap.state();
        this.renderedHasAuthUrl = !service.getLastAuthUrl().isBlank();

        int centerX = this.width / 2;
        int bottomY = this.height - 28;

        if (snap.isRunning()) {
            this.targets = service.buildServerTargets();
            this.renderedTargetSignature = computeSignature(this.targets);

            int maxPage = Math.max(0, (targets.size() - 1) / ROWS_PER_PAGE);
            if (page > maxPage) page = maxPage;

            int listTop = 50;
            int listWidth = Math.min(460, this.width - 28);
            int rightEdge = centerX + listWidth / 2;

            int start = page * ROWS_PER_PAGE;
            int end = Math.min(targets.size(), start + ROWS_PER_PAGE);
            for (int i = start; i < end; i++) {
                ServerTarget target = targets.get(i);
                int rowY = listTop + (i - start) * ROW_HEIGHT;

                boolean removable = target.customPort() || target.savedManually();
                int joinWidth = 48;
                int btnX = rightEdge - joinWidth;
                if (removable) {
                    int delWidth = 20;
                    btnX -= delWidth + 4;
                    this.addRenderableWidget(Button.builder(Component.literal("x"), b -> {
                                service.removeSavedPort(target);
                                notice = "Removed " + target.deviceLabel() + ":" + target.port();
                                rebuild();
                            })
                            .bounds(rightEdge - delWidth, rowY + 3, delWidth, 20)
                            .tooltip(Tooltip.create(Component.literal("Remove saved port " + target.port())))
                            .build());
                }

                Button joinBtn = Button.builder(Component.literal("Join"), b -> joinTarget(target))
                        .bounds(btnX, rowY + 3, joinWidth, 20)
                        .build();
                joinBtn.active = target.online();
                this.addRenderableWidget(joinBtn);
            }

            // Pagination + action bar
            int barWidth = Math.min(460, this.width - 20);
            int bx = centerX - barWidth / 2;
            Button prev = Button.builder(Component.literal("<"), b -> {
                        if (page > 0) {
                            page--;
                            rebuild();
                        }
                    })
                    .bounds(bx, bottomY, 24, 20)
                    .build();
            prev.active = page > 0;
            this.addRenderableWidget(prev);

            Button next = Button.builder(Component.literal(">"), b -> {
                        if (page < maxPage) {
                            page++;
                            rebuild();
                        }
                    })
                    .bounds(bx + 28, bottomY, 24, 20)
                    .build();
            next.active = page < maxPage;
            this.addRenderableWidget(next);

            this.addRenderableWidget(Button.builder(Component.literal("Refresh"), b -> {
                        notice = "Refreshing tailnet peers...";
                        service.refreshStatusAndPingAsync();
                    })
                    .bounds(bx + 58, bottomY, 64, 20)
                    .build());

            this.addRenderableWidget(Button.builder(Component.literal("+ Port"), b -> {
                        if (this.minecraft != null) {
                            this.minecraft.gui.setScreen(new AddPortScreen(this));
                        }
                    })
                    .bounds(bx + 126, bottomY, 58, 20)
                    .build());

            this.addRenderableWidget(Button.builder(Component.literal("Settings"), b -> openSettings())
                    .bounds(bx + barWidth - 134, bottomY, 66, 20)
                    .build());

            this.addRenderableWidget(Button.builder(Component.literal("Back"), b -> onClose())
                    .bounds(bx + barWidth - 64, bottomY, 64, 20)
                    .build());
        } else {
            this.targets = List.of();
            this.renderedTargetSignature = 0;

            int y = this.height / 2 - 4;
            if (snap.needsAuth()) {
                this.addRenderableWidget(Button.builder(Component.literal("Sign in with Browser (OAuth)"), b -> {
                            notice = "Opening browser sign-in...";
                            service.startBrowserLoginAsync();
                        })
                        .bounds(centerX - 110, y, 220, 20)
                        .build());

                this.addRenderableWidget(Button.builder(Component.literal("Use Auth Key"), b -> {
                            if (this.minecraft != null) {
                                this.minecraft.gui.setScreen(new AuthKeyPromptScreen(this));
                            }
                        })
                        .bounds(centerX - 110, y + 26, 108, 20)
                        .build());

                Button copyBtn = Button.builder(Component.literal("Copy Login URL"), b -> {
                            String url = service.getLastAuthUrl();
                            notice = BrowserLauncher.copyText(url)
                                    ? "Login URL copied to clipboard."
                                    : "Could not copy URL automatically.";
                        })
                        .bounds(centerX + 2, y + 26, 108, 20)
                        .build();
                copyBtn.active = !service.getLastAuthUrl().isBlank();
                this.addRenderableWidget(copyBtn);
            } else if (snap.state() != NodeState.STARTING && snap.state() != NodeState.LOCKED) {
                this.addRenderableWidget(Button.builder(Component.literal("Connect"), b -> {
                            notice = "Starting Tailnet...";
                            service.connectActiveProfileAsync();
                        })
                        .bounds(centerX - 75, y, 150, 20)
                        .build());
            }

            this.addRenderableWidget(Button.builder(Component.literal("Settings"), b -> openSettings())
                    .bounds(centerX - 104, bottomY, 100, 20)
                    .build());
            this.addRenderableWidget(Button.builder(Component.literal("Back"), b -> onClose())
                    .bounds(centerX + 4, bottomY, 100, 20)
                    .build());
        }
    }

    @Override
    public void tick() {
        tickCounter++;
        Snapshot snap = service.getSnapshot();
        boolean authUrlChanged = (!service.getLastAuthUrl().isBlank()) != renderedHasAuthUrl;
        if (snap.state() != renderedState || authUrlChanged) {
            rebuild();
            return;
        }
        if (snap.isRunning() && tickCounter % 20 == 0) {
            int sig = computeSignature(service.buildServerTargets());
            if (sig != renderedTargetSignature) {
                rebuild();
            }
        }
    }

    @Override
    protected void renderTailnet(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        Snapshot snap = service.getSnapshot();
        int centerX = this.width / 2;

        graphics.centeredText(this.font, this.title, centerX, 14, COLOR_WHITE);

        String profileLabel = service.getConfig().getActiveProfile().getLabel();
        String stateText = formatStateLabel(snap.state(), profileLabel);
        int stateColor = switch (snap.state()) {
            case RUNNING -> COLOR_GREEN;
            case STARTING -> COLOR_CYAN;
            case NEEDS_LOGIN, EXPIRED, NEEDS_MACHINE_AUTH -> COLOR_AMBER;
            case LOCKED, ERROR -> COLOR_RED;
            default -> COLOR_MUTED;
        };
        graphics.centeredText(this.font, stateText, centerX, 28, stateColor);

        if (snap.isRunning()) {
            int listWidth = Math.min(460, this.width - 28);
            int leftEdge = centerX - listWidth / 2;
            int listTop = 50;
            int textMaxW = listWidth - 88;

            if (targets.isEmpty()) {
                graphics.centeredText(this.font,
                        "No tailnet peers visible. Use '+ Port' to add a device manually.",
                        centerX, this.height / 2 - 8, COLOR_MUTED);
            } else {
                int start = page * ROWS_PER_PAGE;
                int end = Math.min(targets.size(), start + ROWS_PER_PAGE);
                for (int i = start; i < end; i++) {
                    ServerTarget t = targets.get(i);
                    int rowY = listTop + (i - start) * ROW_HEIGHT;

                    if (i > start) {
                        graphics.fill(leftEdge, rowY - 2, leftEdge + listWidth, rowY - 1, COLOR_DIVIDER);
                    }

                    String portSuffix = ":" + t.port();
                    String header = trimToWidth(t.deviceLabel() + "  " + t.host() + portSuffix, textMaxW);
                    int nameColor = t.customPort() ? COLOR_CYAN : (t.online() ? COLOR_WHITE : COLOR_MUTED);
                    graphics.text(this.font, header, leftEdge + 2, rowY + 3, nameColor);

                    String route = !t.online() ? "Offline"
                            : (t.direct() ? "DIRECT" : (t.relay().isBlank() ? "TAILNET" : "DERP:" + t.relay()));
                    PingResult ping = service.getPing(t);
                    String detail;
                    int detailColor = COLOR_MUTED;
                    if (!t.online()) {
                        detail = "Peer offline";
                    } else if (ping == null) {
                        detail = route + " · Pinging...";
                    } else if (!ping.online()) {
                        detail = route + " · No MC server on :" + t.port();
                    } else {
                        String motdPart = ping.motd().isBlank() ? "" : " · " + ping.motd();
                        String rttPart = ping.latencyMs() >= 0 ? " · " + ping.latencyMs() + "ms" : "";
                        detail = route + " · " + ping.playersOnline() + "/" + ping.playersMax()
                                + " · " + ping.version() + rttPart + motdPart;
                        detailColor = t.direct() ? COLOR_GREEN : COLOR_AMBER;
                    }
                    graphics.text(this.font, trimToWidth(detail, textMaxW), leftEdge + 2, rowY + 15, detailColor);
                }

                int maxPage = Math.max(1, (targets.size() + ROWS_PER_PAGE - 1) / ROWS_PER_PAGE);
                graphics.centeredText(this.font, (page + 1) + "/" + maxPage, centerX, this.height - 42, COLOR_MUTED);
            }
        } else {
            int msgY = this.height / 2 - 36;
            if (snap.state() == NodeState.EXPIRED) {
                graphics.centeredText(this.font,
                        "Tailscale session expired — sign in again to reconnect.", centerX, msgY, COLOR_AMBER);
                graphics.centeredText(this.font,
                        "Tip: tailnet admins can disable key expiry for this device in the Admin Console.",
                        centerX, msgY + 14, COLOR_MUTED);
            } else if (snap.state() == NodeState.NEEDS_LOGIN) {
                graphics.centeredText(this.font,
                        "Sign in to connect this profile to your tailnet.", centerX, msgY, COLOR_WHITE);
            } else if (snap.state() == NodeState.NEEDS_MACHINE_AUTH) {
                graphics.centeredText(this.font,
                        "Device approval required in your Tailscale Admin Console.", centerX, msgY, COLOR_AMBER);
            } else if (snap.state() == NodeState.STARTING) {
                graphics.centeredText(this.font,
                        "Connecting embedded tsnet node...", centerX, msgY, COLOR_CYAN);
            } else if (snap.errorMessage() != null && !snap.errorMessage().isBlank()) {
                graphics.centeredText(this.font,
                        trimToWidth(snap.errorMessage(), this.width - 40), centerX, msgY, COLOR_RED);
            }
        }

        if (!notice.isBlank()) {
            graphics.centeredText(this.font, trimToWidth(notice, this.width - 40), centerX, 41, COLOR_CYAN);
        }
    }

    private void joinTarget(ServerTarget target) {
        if (this.minecraft == null) return;
        try {
            ActiveTunnelSession.Session session = service.openGameTunnel(target);
            ServerAddress localAddr = ServerAddress.parseString("127.0.0.1:" + session.tcpProxy().localPort());
            ServerData data = new ServerData(
                    target.deviceLabel() + ":" + target.port(),
                    localAddr.getHost() + ":" + localAddr.getPort(),
                    ServerData.Type.OTHER
            );
            ConnectScreen.startConnecting(this, this.minecraft, localAddr, data, false, null);
        } catch (Exception e) {
            notice = "Join failed: " + e.getMessage();
        }
    }

    private void openSettings() {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(new TailnetSettingsScreen(this));
        }
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }

    private String trimToWidth(String text, int maxPx) {
        if (text == null) return "";
        if (this.font.width(text) <= maxPx) return text;
        String ellipsis = "...";
        int limit = Math.max(10, maxPx - this.font.width(ellipsis));
        String out = text;
        while (out.length() > 1 && this.font.width(out) > limit) {
            out = out.substring(0, out.length() - 1);
        }
        return out + ellipsis;
    }

    private static int computeSignature(List<ServerTarget> list) {
        int h = 1;
        for (ServerTarget t : list) {
            h = 31 * h + t.key().hashCode();
            h = 31 * h + (t.online() ? 1 : 0);
            h = 31 * h + (t.direct() ? 1 : 0);
        }
        return h;
    }

    private static String formatStateLabel(NodeState state, String profile) {
        String label = switch (state) {
            case RUNNING -> "Connected";
            case STARTING -> "Connecting...";
            case NEEDS_LOGIN -> "Sign-in required";
            case EXPIRED -> "Session expired";
            case NEEDS_MACHINE_AUTH -> "Awaiting approval";
            case LOCKED -> "Profile in use";
            case ERROR -> "Error";
            default -> "Disconnected";
        };
        return "Profile: " + profile + "  ·  " + label;
    }
}

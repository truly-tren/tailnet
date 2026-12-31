// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.gui;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.serialization.JsonOps;
import dev.tailnet.client.TailnetClientMod;
import dev.tailnet.core.TailnetService;
import dev.tailnet.core.TailnetService.ServerTarget;
import dev.tailnet.core.proxy.ActiveTunnelSession;
import dev.tailnet.core.slp.MinecraftSlpPinger.PingResult;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.components.SelectableEntry;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.FaviconTexture;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;

import java.io.ByteArrayInputStream;
import java.util.Arrays;
import java.util.List;

/**
 * Vanilla-identical Multiplayer server list entry for a Tailscale peer.
 * Displays live MOTD and server icon from SLP ping, defaults its name to the peer IPv4,
 * shows dark-gray key expiry parentheses left of the ping bars (when expiry exists),
 * and shows "Can't connect to server" + "Offline" hover text when offline.
 */
public final class TailscaleServerEntry extends ServerSelectionList.Entry implements SelectableEntry {
    private static final int ICON_SIZE = 32;
    private static final int STATUS_ICON_W = 10;
    private static final int STATUS_ICON_H = 8;

    private static final Identifier UNREACHABLE_SPRITE = Identifier.withDefaultNamespace("server_list/unreachable");
    private static final Identifier PING_1_SPRITE = Identifier.withDefaultNamespace("server_list/ping_1");
    private static final Identifier PING_2_SPRITE = Identifier.withDefaultNamespace("server_list/ping_2");
    private static final Identifier PING_3_SPRITE = Identifier.withDefaultNamespace("server_list/ping_3");
    private static final Identifier PING_4_SPRITE = Identifier.withDefaultNamespace("server_list/ping_4");
    private static final Identifier PING_5_SPRITE = Identifier.withDefaultNamespace("server_list/ping_5");
    private static final Identifier PINGING_1_SPRITE = Identifier.withDefaultNamespace("server_list/pinging_1");
    private static final Identifier PINGING_2_SPRITE = Identifier.withDefaultNamespace("server_list/pinging_2");
    private static final Identifier PINGING_3_SPRITE = Identifier.withDefaultNamespace("server_list/pinging_3");
    private static final Identifier PINGING_4_SPRITE = Identifier.withDefaultNamespace("server_list/pinging_4");
    private static final Identifier PINGING_5_SPRITE = Identifier.withDefaultNamespace("server_list/pinging_5");
    private static final Identifier JOIN_SPRITE = Identifier.withDefaultNamespace("server_list/join");
    private static final Identifier JOIN_HIGHLIGHTED_SPRITE = Identifier.withDefaultNamespace("server_list/join_highlighted");

    private static final Component CANT_CONNECT_TEXT = Component.translatable("multiplayer.status.cannot_connect")
            .withStyle(ChatFormatting.DARK_RED);
    private static final Component PINGING_TEXT = Component.translatable("multiplayer.status.pinging");
    private static final Component OFFLINE_TOOLTIP = Component.translatable("tailnet.status.offline");

    private final JoinMultiplayerScreen screen;
    private final Minecraft minecraft;
    private final TailnetService service;
    private final ServerTarget target;
    private final FaviconTexture icon;

    private byte[] lastIconBytes;
    private String lastDescJson = "";
    private Component cachedMotd = Component.empty();

    public TailscaleServerEntry(JoinMultiplayerScreen screen, Minecraft minecraft, ServerTarget target) {
        this.screen = screen;
        this.minecraft = minecraft;
        this.service = TailnetClientMod.service();
        this.target = target;
        this.icon = FaviconTexture.forServer(minecraft.getTextureManager(), "tailnet_" + target.key().replace(':', '_'));
    }

    public ServerTarget target() {
        return target;
    }

    @Override
    public void extractContent(GuiGraphicsExtractor graphics, boolean hovered) {
        int x = this.getContentX();
        int y = this.getContentY();
        int right = this.getContentRight();
        int width = this.getContentWidth();

        PingResult ping = service.getPing(target);
        updateIconIfChanged(ping);

        // Server name (defaults to IPv4 address, editable via Edit screen).
        graphics.text(this.minecraft.font, target.displayName(), x + ICON_SIZE + 3, y + 1, 0xFFFFFFFF);

        // MOTD / status text (2 lines max, mirroring OnlineServerEntry).
        Component motd = resolveMotd(ping);
        List<FormattedCharSequence> lines = this.minecraft.font.split(motd, Math.max(40, width - ICON_SIZE - 2));
        for (int i = 0; i < Math.min(2, lines.size()); i++) {
            graphics.text(this.minecraft.font, lines.get(i), x + ICON_SIZE + 3, y + 12 + 9 * i, 0xFF808080);
        }

        // Server icon (32x32).
        graphics.blit(GuiPipeline.TEXTURED, this.icon.textureLocation(), x, y, 0.0F, 0.0F, ICON_SIZE, ICON_SIZE, ICON_SIZE, ICON_SIZE);

        // Ping bars icon on the right.
        int pingIconX = right - STATUS_ICON_W - 5;
        Identifier sprite;
        Component pingTooltip;
        if (!target.online()) {
            sprite = UNREACHABLE_SPRITE;
            pingTooltip = OFFLINE_TOOLTIP;
        } else if (ping == null) {
            sprite = pingingSprite();
            pingTooltip = PINGING_TEXT;
        } else if (!ping.online()) {
            sprite = UNREACHABLE_SPRITE;
            pingTooltip = OFFLINE_TOOLTIP;
        } else {
            sprite = latencySprite(ping.latencyMs());
            pingTooltip = ping.latencyMs() >= 0
                    ? Component.literal(ping.latencyMs() + " ms")
                    : Component.translatable("multiplayer.status.online");
        }
        graphics.blitSprite(GuiPipeline.TEXTURED, sprite, pingIconX, y, STATUS_ICON_W, STATUS_ICON_H);

        // Key expiry badge in dark gray (&8) parentheses directly left of the ping bars.
        int nextRightX = pingIconX - 5;
        if (!target.expiryText().isBlank()) {
            Component expiryComp = Component.literal("(" + target.expiryText() + ")")
                    .withStyle(ChatFormatting.DARK_GRAY);
            int expiryW = this.minecraft.font.width(expiryComp);
            graphics.text(this.minecraft.font, expiryComp, nextRightX - expiryW, y + 1, 0xFF555555);
            nextRightX -= expiryW + 5;
        }

        // Player count (online/max) when ping succeeded.
        if (target.online() && ping != null && ping.online()) {
            Component players = Component.literal(String.valueOf(ping.playersOnline()))
                    .withStyle(ChatFormatting.GRAY)
                    .append(Component.literal("/").withStyle(ChatFormatting.DARK_GRAY))
                    .append(Component.literal(String.valueOf(ping.playersMax())).withStyle(ChatFormatting.GRAY));
            int playersW = this.minecraft.font.width(players);
            graphics.text(this.minecraft.font, players, nextRightX - playersW, y + 1, 0xFFFFFFFF);
        }

        int relMouseX = graphics.mouseX() - x;
        int relMouseY = graphics.mouseY() - y;

        // Ping icon hover tooltip ("Offline" when offline/unreachable, ms when online).
        if (relMouseX >= right - x - 15 && relMouseX <= right - x - 5 && relMouseY >= 0 && relMouseY <= STATUS_ICON_H) {
            graphics.setTooltipForNextFrame(pingTooltip, graphics.mouseX(), graphics.mouseY());
        }

        // Hover join arrow on the 32x32 icon (only when online).
        if (hovered && target.online()) {
            graphics.fill(x, y, x + ICON_SIZE, y + ICON_SIZE, 0xA0909090);
            boolean overJoin = this.mouseOverRightHalf(relMouseX, relMouseY, ICON_SIZE);
            graphics.blitSprite(
                    GuiPipeline.TEXTURED,
                    overJoin ? JOIN_HIGHLIGHTED_SPRITE : JOIN_SPRITE,
                    x, y, ICON_SIZE, ICON_SIZE
            );
        }
    }

    private Component resolveMotd(PingResult ping) {
        if (!target.online()) {
            return CANT_CONNECT_TEXT;
        }
        if (ping == null) {
            return PINGING_TEXT;
        }
        if (!ping.online()) {
            return CANT_CONNECT_TEXT;
        }
        String raw = ping.descriptionJson() == null ? "" : ping.descriptionJson();
        if (!raw.equals(lastDescJson)) {
            lastDescJson = raw;
            cachedMotd = parseMotdComponent(raw, ping.motd());
        }
        return cachedMotd;
    }

    private static Component parseMotdComponent(String descJson, String fallbackPlain) {
        if (descJson != null && !descJson.isBlank()) {
            try {
                JsonElement el = JsonParser.parseString(descJson);
                return ComponentSerialization.CODEC.parse(JsonOps.INSTANCE, el)
                        .result()
                        .orElseGet(() -> Component.literal(fallbackPlain == null ? "" : fallbackPlain));
            } catch (Exception ignored) {
            }
        }
        return Component.literal(fallbackPlain == null ? "" : fallbackPlain);
    }

    private void updateIconIfChanged(PingResult ping) {
        byte[] bytes = (ping != null && ping.online()) ? ping.iconBytes() : null;
        if (Arrays.equals(bytes, this.lastIconBytes)) {
            return;
        }
        this.lastIconBytes = bytes;
        if (bytes == null || bytes.length == 0) {
            this.icon.clear();
            return;
        }
        try {
            NativeImage image = NativeImage.read(new ByteArrayInputStream(bytes));
            this.icon.upload(image);
        } catch (Exception e) {
            this.icon.clear();
        }
    }

    private static Identifier latencySprite(long latencyMs) {
        if (latencyMs < 0L) return PING_1_SPRITE;
        if (latencyMs < 150L) return PING_5_SPRITE;
        if (latencyMs < 300L) return PING_4_SPRITE;
        if (latencyMs < 600L) return PING_3_SPRITE;
        if (latencyMs < 1000L) return PING_2_SPRITE;
        return PING_1_SPRITE;
    }

    private static Identifier pingingSprite() {
        int frame = (int) ((System.currentTimeMillis() / 100L) % 8L);
        if (frame > 4) frame = 8 - frame;
        return switch (frame) {
            case 1 -> PINGING_2_SPRITE;
            case 2 -> PINGING_3_SPRITE;
            case 3 -> PINGING_4_SPRITE;
            case 4 -> PINGING_5_SPRITE;
            default -> PINGING_1_SPRITE;
        };
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.isLeftMouse()) {
            int relX = (int) event.x() - this.getContentX();
            int relY = (int) event.y() - this.getContentY();
            if (target.online() && (this.mouseOverRightHalf(relX, relY, ICON_SIZE) || doubleClick)) {
                this.join();
                return true;
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.isSelection()) {
            this.join();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void join() {
        if (!target.online()) {
            return;
        }
        try {
            ActiveTunnelSession.Session session = service.openGameTunnel(target);
            ServerAddress localAddr = ServerAddress.parseString("127.0.0.1:" + session.tcpProxy().localPort());
            ServerData data = new ServerData(
                    target.displayName(),
                    localAddr.getHost() + ":" + localAddr.getPort(),
                    ServerData.Type.OTHER
            );
            data.setResourcePackStatus(TailnetEditServerScreen.toVanillaPackStatus(target.packPolicy()));
            ConnectScreen.startConnecting(this.screen, this.minecraft, localAddr, data, false, null);
        } catch (Exception e) {
            // Keep screen open; error is logged by TailnetService.
        }
    }

    @Override
    public Component getNarration() {
        return Component.literal(target.displayName());
    }

    @Override
    protected boolean matches(ServerSelectionList.Entry other) {
        return other instanceof TailscaleServerEntry t && t.target.key().equals(this.target.key());
    }

    @Override
    public void close() {
        this.icon.close();
    }
}

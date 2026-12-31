// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.gui;

/**
 * Duck interface implemented by {@code ServerSelectionListMixin} so
 * {@code JoinMultiplayerScreenMixin} can refresh Tailscale server entries cleanly.
 */
public interface TailscaleListAccess {
    void tailnet$refreshTailscaleServers();
    void tailnet$closeTailscaleEntries();
}

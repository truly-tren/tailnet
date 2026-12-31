// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.compat;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import dev.tailnet.client.gui.TailscaleServersScreen;

/**
 * Optional Mod Menu integration opening the Tailscale Servers screen.
 */
public final class TailnetModMenuIntegration implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return TailscaleServersScreen::new;
    }
}

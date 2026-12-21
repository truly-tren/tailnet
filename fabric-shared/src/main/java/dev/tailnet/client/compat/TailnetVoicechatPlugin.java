// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.client.compat;

import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.events.ClientVoicechatInitializationEvent;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Dynamic Simple Voice Chat client integration.
 * Loaded only when Simple Voice Chat is installed (via the "voicechat" Fabric entrypoint).
 * Replaces the client UDP socket with {@link TailnetVoicechatSocket}, which passes
 * non-Tailnet servers straight through to the default socket and transparently proxies
 * Tailnet servers (including custom ports and voice_host) over tsnet UDP.
 */
public final class TailnetVoicechatPlugin implements VoicechatPlugin {
    private static final Logger LOG = LoggerFactory.getLogger("tailnet");

    @Override
    public String getPluginId() {
        return "tailnet";
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        registration.registerEvent(ClientVoicechatInitializationEvent.class, this::onClientInit);
    }

    private void onClientInit(ClientVoicechatInitializationEvent event) {
        event.setSocketImplementation(new TailnetVoicechatSocket(event.getSocketImplementation()));
        LOG.info("Registered dynamic Simple Voice Chat Tailnet UDP socket");
    }
}

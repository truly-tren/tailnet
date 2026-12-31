# Tailnet

Universal Fabric mod (**Minecraft 26.4.1**, Java 25, `AGPL-3.0-only`) that embeds an official Tailscale node (`tailscale.com/tsnet`) via a static Go sidecar helper, letting players join and host Tailscale Minecraft servers (plus Simple Voice Chat over UDP) without installing the standalone Tailscale desktop app.

## Requirements
- **Minecraft:** 26.4.1
- **Loader:** Fabric Loader (`>=0.20.1`) + Fabric API
- **Java:** 25
- **Same JAR** works on client-only, dedicated-server-only, or both. Bundles static helpers for `linux`, `windows`, and `darwin` (`amd64` and `arm64`).

## Joining Servers
1. Open **Multiplayer** and click **Tailscale Servers**.
2. Sign in with **Browser Login** or paste an Auth Key.
3. Visible tailnet peers are automatically added to your normal Minecraft server list (`servers.dat`) using their Tailscale IPv4 address. Edit, reorder, folder, or set resource pack policies just like any vanilla server.
4. You can also connect to **any** Tailscale address (`100.64.0.0/10`, `fd7a:115c:a1e0::/48`, `*.ts.net`, or a peer name) directly via **Add Server** or **Direct Connection**.
5. Deleting an auto-added peer hides it so it stays removed; restore it anytime from **Tailscale Servers → Hidden Devices**.

## Hosting
- **Open to LAN:** Open the in-game multiplayer/world options screen and toggle **Tailscale: ON** (preference is saved). If sign-in is required, only the host sees the login prompt in chat with a browser login link and `/authkey (authkey)` (intercepted client-side so keys are omitted from chat, command history, and logs).
- **Dedicated Server:** Drop the same JAR into `mods/`. If sign-in is required, check the server console for the browser login link and run `/authkey <authkey>` in the console (console-only; not logged by the mod). Once connected, the server's Minecraft port is exposed at its Tailscale IP.

## Notes
- **Multiple accounts:** Manage accounts under **Tailscale Servers → Profiles** (one active profile at a time).
- **Key expiry:** Devices with an active Tailscale key expiry show `(Xd left)` / `(Xh left)` / `(Expired)` in dark gray parentheses next to the ping bars. Disable key expiry in the Tailscale Admin Console to hide it.
- **Simple Voice Chat & UDP:** Routed transparently through the Tailscale tunnel once joined to a Tailscale Minecraft server.
- **Desktop Tailscale:** If the embedded node isn't signed in, connections fall through to normal OS/vanilla networking so standalone Tailscale continues to work.
- **Custom ports:** Use **Tailscale Servers → Add Port...** or type `ip:port` directly in **Add Server** / **Direct Connection**. (Tailscale does not expose remote peers' listening ports or outbound ACL rules to clients.)

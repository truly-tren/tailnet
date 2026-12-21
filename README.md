# Tailnet

Client-side Fabric mod (**Minecraft 26.3** and **26.4.1**, Java 25, `AGPL-3.0-only`) that embeds an official Tailscale node (`tailscale.com/tsnet`) via a lightweight static Go sidecar helper, letting players join Tailscale-hosted Java servers (and Simple Voice Chat over UDP) without installing the standalone Tailscale desktop app.

## What's Included
- **Title Screen:** Splits the vanilla `Multiplayer` row into `[ Multiplayer ][ Tailnet ]`. Vanilla Multiplayer is untouched.
- **Tailnet Server Menu:** Shows online tailnet peers (auto-probing `25565/TCP` + any custom ports you've saved for each device via Minecraft SLP ping: MOTD, players, version, RTT, Direct vs DERP). Supports multiple devices and multiple saved ports per device. Connecting to a custom port saves it automatically for that `(profile, device)`.
- **Mod Menu Settings (`ModMenuApi`):** Multi-account profile switcher (**one active profile at a time**), editable node hostname, optional Headscale `ControlURL`, optional Auth Key login (browser OAuth preferred), auto-reconnect toggle, and an optional external helper binary override for non-bundled CPU architectures.
- **Simple Voice Chat (Dynamic):** Official `VoicechatPlugin` implementing `ClientVoicechatSocket` (`voicechat` entrypoint). Only loaded when Simple Voice Chat is installed; dynamically routes the server's actual voice port and `voice_host` over `tsnet` UDP without requiring extra local ports.
- **Key Expiry & Multi-Instance Safety:** Persists node keys (`Ephemeral: false`) in a shared OS directory (`~/.local/share/tailnet`, `%LOCALAPPDATA%\Tailnet`, `~/Library/Application Support/tailnet`), locks active profiles against concurrent Minecraft windows, disables `tsnet` telemetry log uploads (`TS_NO_LOGS_NO_SUPPORT=true`), and stops retrying cleanly on `NeedsLogin` / expired keys with a one-click **Sign in with Browser** button.
- **Universal Packaging:** Compresses static `CGO_ENABLED=0` binaries for `linux/amd64`, `linux/arm64`, `windows/amd64`, `windows/arm64`, `darwin/amd64`, and `darwin/arm64` inside one JAR. Only the host's binary is extracted once (SHA-256 verified) to the shared cache dir.

> **Note on GeyserMC / Bedrock & Key Expiry:**
> - This mod is **client-only** (`"environment": "client"`). Server hosts run Tailscale separately on their server machine. Bedrock/GeyserMC (`19132/UDP`) support is intentionally out of scope for now (Bedrock clients cannot run Fabric mods).
> - Tailscale expires node keys after 180 days by default unless the **tailnet admin** disables key expiry in the Admin Console (or uses tagged nodes). A client mod cannot override that policy.

## Building on Arch Linux

### 1. Install prerequisites
```bash
sudo pacman -S --needed jdk25-openjdk go gradle gzip coreutils
# Verify Java 25 and Go are active (switch with archlinux-java if needed)
java -version
go version
```
*(Note: `tailscale.com/tsnet` requires a recent Go toolchain — Go 1.26+ / 1.27+ as shipped by Arch `extra/go`. If you have multiple JDKs installed, run `sudo archlinux-java set java-25-openjdk`.)*

### 2. Build everything (Go helpers + both MC 26.3 & 26.4.1 JARs)
```bash
chmod +x scripts/build-helper.sh scripts/build-all.sh
./scripts/build-all.sh
```
For fast local testing on Arch (`linux/amd64` only, skips cross-compiling the other 5 targets):
```bash
./scripts/build-all.sh --host-only
```
Output JARs:
- `fabric-26.3/build/libs/tailnet-0.1.0+mc26.3.jar`
- `fabric-26.4.1/build/libs/tailnet-0.1.0+mc26.4.1.jar`

### 3. Run unit tests (pure Java core)
```bash
gradle :tailnet-core:test
```

### 4. Generate a Gradle wrapper (optional)
If you want `./gradlew` in your Git repo:
```bash
gradle wrapper --gradle-version 9.8.0
```

## Using a Custom Helper Binary (Other Architectures)
For platforms not bundled in the universal JAR (e.g., `linux/riscv64`, `linux/386`, `freebsd/amd64`), compile `tailnet-helper` on that platform:
```bash
cd tailnet-helper
CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o tailnet-helper .
```
Then set **External helper path** in Tailnet Settings (or `externalHelperPath` in `~/.local/share/tailnet/config.json`).

## Modrinth Content Disclosure Reminder
When submitting to Modrinth, disclose:
1. Opens external network connections to Tailscale (or a user-configured Headscale `ControlURL`) and peer servers inside the user's tailnet.
2. Bundles a static Go executable built from `tailnet-helper/` using `tailscale.com/tsnet` (BSD-3-Clause, compatible with `AGPL-3.0-only`).

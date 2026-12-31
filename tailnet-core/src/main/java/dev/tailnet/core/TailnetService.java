// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.core;

import dev.tailnet.core.config.ConfigStore;
import dev.tailnet.core.config.SavedDevice;
import dev.tailnet.core.config.ServerOverride;
import dev.tailnet.core.config.TailnetConfig;
import dev.tailnet.core.config.TailnetProfile;
import dev.tailnet.core.ipc.HelperClient;
import dev.tailnet.core.ipc.TailnetStatus.NodeState;
import dev.tailnet.core.ipc.TailnetStatus.PeerInfo;
import dev.tailnet.core.ipc.TailnetStatus.Snapshot;
import dev.tailnet.core.ipc.TunnelDialer;
import dev.tailnet.core.platform.BrowserLauncher;
import dev.tailnet.core.platform.HelperExtractor;
import dev.tailnet.core.platform.ProfileLock;
import dev.tailnet.core.platform.TailnetPaths;
import dev.tailnet.core.proxy.ActiveTunnelSession;
import dev.tailnet.core.proxy.LocalTcpProxy;
import dev.tailnet.core.slp.MinecraftSlpPinger;
import dev.tailnet.core.slp.MinecraftSlpPinger.PingResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Central coordinator for Tailnet profiles, sidecar lifecycle, OAuth/auth-key
 * authentication, key-expiry edge cases, saved device ports, hidden devices,
 * local server overrides, host TCP port exposure, and server probing.
 * Pure Java with no Minecraft dependencies.
 */
public final class TailnetService implements Closeable {
    private static final Logger LOG = LoggerFactory.getLogger("tailnet");
    private static final AtomicInteger IO_SEQ = new AtomicInteger(1);

    public record ServerTarget(
            String profileId,
            String nodeId,
            String deviceLabel,
            String displayName,
            String host,
            int port,
            boolean online,
            boolean direct,
            String relay,
            boolean customPort,
            boolean savedManually,
            String expiryText,
            ServerOverride.PackPolicy packPolicy
    ) {
        public String key() {
            return nodeId + ":" + port;
        }

        public String addressWithPort() {
            return port == SavedDevice.DEFAULT_PORT ? host : TunnelDialer.formatHostPort(host, port);
        }
    }

    public record HiddenDevice(
            String profileId,
            String nodeId,
            String label,
            String host,
            boolean online
    ) {
    }

    private final ConfigStore configStore;
    private final TailnetConfig config;
    private final ExecutorService ioPool;
    private final ScheduledExecutorService scheduler;
    private final Map<String, PingResult> pingCache = new ConcurrentHashMap<>();
    private final AtomicBoolean connecting = new AtomicBoolean(false);
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);
    private final Map<Integer, String> exposedPorts = new ConcurrentHashMap<>();

    private volatile Snapshot snapshot = Snapshot.disconnected();
    private volatile String lastAuthUrl = "";
    private volatile HelperClient helper;
    private volatile ProfileLock activeLock;
    private volatile ScheduledFuture<?> pollTask;
    private volatile ScheduledFuture<?> reconnectTask;
    private volatile int reconnectAttempt = 0;
    private volatile Consumer<Snapshot> stateListener;

    public TailnetService(String defaultHostname) {
        this.configStore = new ConfigStore(TailnetPaths.configFile());
        this.config = configStore.load(defaultHostname);
        this.ioPool = Executors.newFixedThreadPool(8, r -> {
            Thread t = new Thread(r, "tailnet-io-" + IO_SEQ.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "tailnet-sched");
            t.setDaemon(true);
            return t;
        });
    }

    public void setStateListener(Consumer<Snapshot> listener) {
        this.stateListener = listener;
    }

    public TailnetConfig getConfig() {
        return config;
    }

    public void saveConfig() {
        configStore.save(config);
    }

    public Snapshot getSnapshot() {
        return snapshot;
    }

    public String getLastAuthUrl() {
        return lastAuthUrl;
    }

    public String getSelfAddress() {
        PeerInfo self = snapshot.self();
        return self != null ? self.preferredAddress() : "";
    }

    public PingResult getPing(ServerTarget target) {
        return pingCache.get(target.key());
    }

    public void pingTargetAsync(ServerTarget target, Consumer<PingResult> callback) {
        if (target == null) {
            return;
        }
        if (!target.online()) {
            PingResult offline = PingResult.offline("Offline");
            pingCache.put(target.key(), offline);
            if (callback != null) callback.accept(offline);
            return;
        }
        HelperClient h = helper;
        if (h == null || !snapshot.isRunning()) {
            PingResult cached = pingCache.get(target.key());
            if (callback != null) callback.accept(cached != null ? cached : PingResult.offline("Offline"));
            return;
        }
        TunnelDialer dialer = h.dialer();
        ioPool.execute(() -> {
            PingResult result = MinecraftSlpPinger.ping(dialer, target.host(), target.port());
            pingCache.put(target.key(), result);
            if (callback != null) callback.accept(result);
        });
    }

    public void startIfAutoReconnect() {
        TailnetProfile profile = config.getActiveProfile();
        if (profile.isAutoReconnect()) {
            connectActiveProfileAsync();
        }
    }

    public void connectActiveProfileAsync() {
        if (shuttingDown.get()) return;
        ioPool.execute(this::connectActiveProfileBlocking);
    }

    public synchronized void connectActiveProfileBlocking() {
        if (shuttingDown.get()) return;
        if (!connecting.compareAndSet(false, true)) {
            return;
        }
        try {
            cancelReconnect();
            disconnectInternal();

            TailnetProfile profile = config.getActiveProfile();
            Path lockFile = TailnetPaths.profileLockFile(profile.getId());
            Optional<ProfileLock> acquired = ProfileLock.tryAcquire(lockFile);
            if (acquired.isEmpty()) {
                applySnapshot(Snapshot.locked("Profile '" + profile.getLabel() + "' is open in another Minecraft window"));
                return;
            }
            activeLock = acquired.get();
            applySnapshot(new Snapshot(NodeState.STARTING, "Starting", "", false, "", null, List.of()));

            Path binary = HelperExtractor.resolveHelper(TailnetPaths.helperCacheDir());
            HelperClient client = HelperClient.spawn(binary, new HelperListener());
            helper = client;

            Path stateDir = TailnetPaths.profileDir(profile.getId());
            Snapshot initial = client.startNode(
                    stateDir,
                    profile.getHostname(),
                    profile.getControlUrl(),
                    profile.getAuthKey()
            );
            applySnapshot(initial);
            reconnectAttempt = 0;

            startStatusPolling();
            if (initial.isRunning()) {
                reapplyExposedPorts();
                refreshStatusAndPingAsync();
            }
        } catch (IOException e) {
            LOG.warn("Failed to start Tailnet helper: {}", e.getMessage());
            disconnectInternal();
            applySnapshot(Snapshot.error(e.getMessage()));
            scheduleReconnectIfAllowed();
        } finally {
            connecting.set(false);
        }
    }

    public void switchProfile(String profileId) {
        if (config.findProfile(profileId).isEmpty()) {
            return;
        }
        ActiveTunnelSession.clear();
        pingCache.clear();
        config.setActiveProfileId(profileId);
        saveConfig();
        connectActiveProfileAsync();
    }

    public void startBrowserLoginAsync() {
        startBrowserLoginAsync(true);
    }

    public void startBrowserLoginAsync(boolean openBrowser) {
        ioPool.execute(() -> {
            try {
                HelperClient h = helper;
                if (h == null) {
                    connectActiveProfileBlocking();
                    h = helper;
                }
                if (h == null) {
                    return;
                }
                String url = lastAuthUrl;
                if (url == null || url.isBlank() || snapshot.state() == NodeState.EXPIRED) {
                    url = h.loginInteractive();
                }
                if (url != null && !url.isBlank()) {
                    lastAuthUrl = url;
                    if (openBrowser) {
                        BrowserLauncher.openHttpUrl(url);
                    }
                }
                refreshStatusBlocking();
            } catch (IOException e) {
                LOG.warn("Interactive login failed: {}", e.getMessage());
                applySnapshot(Snapshot.error("Login failed: " + e.getMessage()));
            }
        });
    }

    public String requestAuthUrlBlocking() {
        try {
            HelperClient h = helper;
            if (h == null) {
                connectActiveProfileBlocking();
                h = helper;
            }
            if (h == null) {
                return "";
            }
            String url = lastAuthUrl;
            if (url == null || url.isBlank() || snapshot.state() == NodeState.EXPIRED) {
                url = h.loginInteractive();
                if (url != null && !url.isBlank()) {
                    lastAuthUrl = url;
                }
            }
            refreshStatusBlocking();
            return lastAuthUrl;
        } catch (IOException e) {
            LOG.warn("Failed to obtain login URL: {}", e.getMessage());
            return "";
        }
    }

    public void submitAuthKeyAsync(String authKey, boolean persistInProfile) {
        if (authKey == null || authKey.isBlank()) {
            return;
        }
        ioPool.execute(() -> {
            try {
                if (persistInProfile) {
                    config.getActiveProfile().setAuthKey(authKey.trim());
                    saveConfig();
                }
                HelperClient h = helper;
                if (h == null) {
                    connectActiveProfileBlocking();
                    h = helper;
                }
                if (h != null) {
                    h.loginAuthKey(authKey.trim());
                    refreshStatusBlocking();
                }
            } catch (IOException e) {
                LOG.warn("Auth key login failed: {}", e.getMessage());
                applySnapshot(Snapshot.error("Auth key failed: " + e.getMessage()));
            }
        });
    }

    public void logoutAsync() {
        ioPool.execute(() -> {
            cancelReconnect();
            ActiveTunnelSession.clear();
            pingCache.clear();
            lastAuthUrl = "";
            HelperClient h = helper;
            if (h != null) {
                try {
                    h.logout();
                } catch (IOException e) {
                    LOG.warn("Logout returned error: {}", e.getMessage());
                }
            }
            config.getActiveProfile().setAuthKey("");
            saveConfig();
            refreshStatusBlocking();
        });
    }

    public void exposeServerPortAsync(int listenPort, String targetAddr) {
        exposedPorts.put(listenPort, targetAddr);
        ioPool.execute(() -> {
            HelperClient h = helper;
            if (h == null) {
                connectActiveProfileBlocking();
                h = helper;
            }
            if (h == null || !snapshot.isRunning()) {
                return;
            }
            try {
                h.exposeTcp(listenPort, targetAddr);
                LOG.info("Exposing Tailscale TCP port {} -> {}", listenPort, targetAddr);
            } catch (IOException e) {
                LOG.warn("Failed to expose Tailscale port {}: {}", listenPort, e.getMessage());
            }
        });
    }

    public void unexposeServerPortAsync(int listenPort) {
        exposedPorts.remove(listenPort);
        ioPool.execute(() -> {
            HelperClient h = helper;
            if (h == null) return;
            try {
                h.unexposeTcp(listenPort);
            } catch (IOException e) {
                LOG.debug("Failed to unexpose Tailscale port {}: {}", listenPort, e.getMessage());
            }
        });
    }

    private void reapplyExposedPorts() {
        HelperClient h = helper;
        if (h == null || exposedPorts.isEmpty()) return;
        for (Map.Entry<Integer, String> entry : exposedPorts.entrySet()) {
            try {
                h.exposeTcp(entry.getKey(), entry.getValue());
                LOG.info("Re-exposed Tailscale TCP port {} -> {}", entry.getKey(), entry.getValue());
            } catch (IOException e) {
                LOG.warn("Failed to re-expose Tailscale port {}: {}", entry.getKey(), e.getMessage());
            }
        }
    }

    public void refreshStatusAndPingAsync() {
        ioPool.execute(() -> {
            refreshStatusBlocking();
            if (!snapshot.isRunning()) {
                return;
            }
            HelperClient h = helper;
            if (h == null) return;
            TunnelDialer dialer = h.dialer();
            for (ServerTarget target : buildServerTargets()) {
                if (!target.online()) {
                    pingCache.put(target.key(), PingResult.offline("Offline"));
                    continue;
                }
                ioPool.execute(() -> {
                    PingResult result = MinecraftSlpPinger.ping(dialer, target.host(), target.port());
                    pingCache.put(target.key(), result);
                });
            }
        });
    }

    private void refreshStatusBlocking() {
        HelperClient h = helper;
        if (h == null) return;
        try {
            Snapshot next = h.fetchStatus();
            applySnapshot(next);
        } catch (IOException e) {
            LOG.debug("Status refresh failed: {}", e.getMessage());
        }
    }

    /**
     * Merges visible tailnet peers with locally saved custom ports, applying ACL port rules,
     * local edit overrides (name defaulting to peer IPv4, resource pack policy), and hiding rules.
     */
    public List<ServerTarget> buildServerTargets() {
        String profileId = config.getActiveProfile().getId();
        long nowEpoch = Instant.now().getEpochSecond();
        Map<String, PeerInfo> liveById = new LinkedHashMap<>();
        for (PeerInfo p : snapshot.peers()) {
            liveById.put(p.id(), p);
        }

        List<ServerTarget> result = new ArrayList<>();
        Set<String> handledNodeIds = new LinkedHashSet<>();

        List<PeerInfo> sortedPeers = new ArrayList<>(liveById.values());
        sortedPeers.sort(Comparator
                .comparing(PeerInfo::online).reversed()
                .thenComparing(PeerInfo::preferredAddress, String.CASE_INSENSITIVE_ORDER));

        for (PeerInfo peer : sortedPeers) {
            handledNodeIds.add(peer.id());
            if (config.isNodeHidden(profileId, peer.id())) {
                continue;
            }
            String host = peer.preferredAddress();
            Optional<SavedDevice> savedOpt = config.findSavedDevice(profileId, peer.id());
            Set<Integer> ports = resolveVisiblePorts(peer, savedOpt);
            String expiryText = peer.formatExpiryText(nowEpoch);

            for (int port : ports) {
                Optional<ServerOverride> ov = config.findServerOverride(profileId, peer.id(), port);
                String defaultName = port == SavedDevice.DEFAULT_PORT
                        ? host
                        : TunnelDialer.formatHostPort(host, port);
                String displayName = ov.map(ServerOverride::getCustomName)
                        .filter(s -> !s.isBlank())
                        .orElse(defaultName);
                ServerOverride.PackPolicy packPolicy = ov.map(ServerOverride::getPackPolicy)
                        .orElse(ServerOverride.PackPolicy.PROMPT);
                result.add(new ServerTarget(
                        profileId,
                        peer.id(),
                        savedOpt.map(SavedDevice::getLabel).orElse(peer.displayName()),
                        displayName,
                        host,
                        port,
                        peer.online(),
                        peer.direct(),
                        peer.relay(),
                        port != SavedDevice.DEFAULT_PORT,
                        false,
                        expiryText,
                        packPolicy
                ));
            }
        }

        for (SavedDevice dev : config.getSavedDevices()) {
            if (!profileId.equals(dev.getProfileId()) || handledNodeIds.contains(dev.getNodeId())) {
                continue;
            }
            if (config.isNodeHidden(profileId, dev.getNodeId())) {
                continue;
            }
            String host = dev.getHost();
            for (int port : dev.getPorts()) {
                Optional<ServerOverride> ov = config.findServerOverride(profileId, dev.getNodeId(), port);
                String defaultName = port == SavedDevice.DEFAULT_PORT
                        ? host
                        : TunnelDialer.formatHostPort(host, port);
                String displayName = ov.map(ServerOverride::getCustomName)
                        .filter(s -> !s.isBlank())
                        .orElse(defaultName);
                ServerOverride.PackPolicy packPolicy = ov.map(ServerOverride::getPackPolicy)
                        .orElse(ServerOverride.PackPolicy.PROMPT);
                result.add(new ServerTarget(
                        profileId,
                        dev.getNodeId(),
                        dev.getLabel(),
                        displayName,
                        host,
                        port,
                        snapshot.isRunning(),
                        false,
                        "",
                        port != SavedDevice.DEFAULT_PORT,
                        true,
                        "",
                        packPolicy
                ));
            }
        }
        return result;
    }

    private static Set<Integer> resolveVisiblePorts(PeerInfo peer, Optional<SavedDevice> savedOpt) {
        Set<Integer> ports = new LinkedHashSet<>();
        if (!peer.allPortsAllowed() && peer.allowedTcpPorts() != null && !peer.allowedTcpPorts().isEmpty()) {
            for (int p : peer.allowedTcpPorts()) {
                if (SavedDevice.isValidPort(p)) {
                    ports.add(p);
                }
            }
        }
        if (ports.isEmpty()) {
            ports.add(SavedDevice.DEFAULT_PORT);
        }
        if (savedOpt.isPresent()) {
            ports.addAll(savedOpt.get().getPorts());
        }
        return ports;
    }

    public List<HiddenDevice> buildHiddenDevices() {
        String profileId = config.getActiveProfile().getId();
        String prefix = profileId + "|";
        Map<String, PeerInfo> liveById = new LinkedHashMap<>();
        for (PeerInfo p : snapshot.peers()) {
            liveById.put(p.id(), p);
        }

        List<HiddenDevice> hidden = new ArrayList<>();
        for (String key : config.getHiddenNodes()) {
            if (!key.startsWith(prefix)) continue;
            String nodeId = key.substring(prefix.length());
            PeerInfo peer = liveById.get(nodeId);
            if (peer != null) {
                hidden.add(new HiddenDevice(profileId, nodeId, peer.displayName(), peer.preferredAddress(), peer.online()));
            } else {
                Optional<SavedDevice> saved = config.findSavedDevice(profileId, nodeId);
                String label = saved.map(SavedDevice::getLabel).orElse(nodeId);
                String host = saved.map(SavedDevice::getHost).orElse(nodeId);
                hidden.add(new HiddenDevice(profileId, nodeId, label, host, false));
            }
        }
        hidden.sort(Comparator.comparing(HiddenDevice::host, String.CASE_INSENSITIVE_ORDER));
        return hidden;
    }

    public void setNodeHidden(String profileId, String nodeId, boolean hidden) {
        config.setNodeHidden(profileId, nodeId, hidden);
        saveConfig();
    }

    public void saveServerOverride(String profileId, String nodeId, int port,
                                   String customName, ServerOverride.PackPolicy packPolicy) {
        ServerOverride ov = config.getOrCreateServerOverride(profileId, nodeId, port);
        ov.setCustomName(customName);
        ov.setPackPolicy(packPolicy);
        saveConfig();
    }

    public void addOrSavePort(String nodeId, String label, String host, int port) {
        if (!SavedDevice.isValidPort(port) || host == null || host.isBlank()) {
            return;
        }
        String profileId = config.getActiveProfile().getId();
        String keyNode = (nodeId == null || nodeId.isBlank()) ? "manual:" + host.trim().toLowerCase() : nodeId.trim();
        SavedDevice dev = config.getOrCreateSavedDevice(profileId, keyNode, label, host);
        dev.addPort(port);
        saveConfig();
        refreshStatusAndPingAsync();
    }

    public void removeSavedPort(ServerTarget target) {
        Optional<SavedDevice> opt = config.findSavedDevice(target.profileId(), target.nodeId());
        if (opt.isEmpty()) {
            return;
        }
        SavedDevice dev = opt.get();
        dev.removePort(target.port());
        pingCache.remove(target.key());
        if (target.savedManually() && dev.getPorts().isEmpty()) {
            config.getSavedDevices().remove(dev);
        }
        saveConfig();
    }

    public void pingHostAsync(String host, int port, Consumer<PingResult> callback) {
        if (host == null || host.isBlank()) {
            return;
        }
        HelperClient h = helper;
        if (h == null || !snapshot.isRunning()) {
            if (callback != null) callback.accept(PingResult.offline("Offline"));
            return;
        }
        String key = host.toLowerCase() + ":" + port;
        TunnelDialer dialer = h.dialer();
        ioPool.execute(() -> {
            PingResult result = MinecraftSlpPinger.ping(dialer, host, port);
            pingCache.put(key, result);
            if (callback != null) callback.accept(result);
        });
    }

    public ActiveTunnelSession.Session openGameTunnel(String host, int port) throws IOException {
        HelperClient h = helper;
        if (h == null || !snapshot.isRunning()) {
            throw new IOException("Tailnet is not connected");
        }
        String profileId = config.getActiveProfile().getId();
        String nodeId = "manual:" + host.trim().toLowerCase();
        for (PeerInfo p : snapshot.peers()) {
            if (host.equalsIgnoreCase(p.preferredAddress())
                    || host.equalsIgnoreCase(p.dnsName())
                    || host.equalsIgnoreCase(p.hostName())
                    || (p.ips() != null && p.ips().stream().anyMatch(ip -> ip.equalsIgnoreCase(host)))) {
                nodeId = p.id();
                break;
            }
        }
        TunnelDialer dialer = h.dialer();
        LocalTcpProxy proxy = new LocalTcpProxy(dialer, host, port);
        ActiveTunnelSession.Session session = new ActiveTunnelSession.Session(
                profileId, nodeId, host, port, proxy, dialer
        );
        ActiveTunnelSession.set(session);
        return session;
    }

    public PeerInfo findPeerByHost(String host) {
        if (host == null || host.isBlank()) return null;
        String clean = host.trim();
        if (clean.startsWith("[") && clean.endsWith("]")) {
            clean = clean.substring(1, clean.length() - 1);
        }
        for (PeerInfo p : snapshot.peers()) {
            if (p == null) continue;
            if (p.ips() != null) {
                for (String ip : p.ips()) {
                    if (ip != null && ip.equalsIgnoreCase(clean)) return p;
                }
            }
            if (p.dnsName() != null && !p.dnsName().isBlank() && p.dnsName().equalsIgnoreCase(clean)) return p;
            if (p.hostName() != null && !p.hostName().isBlank() && p.hostName().equalsIgnoreCase(clean)) return p;
        }
        return null;
    }

    public ActiveTunnelSession.Session openGameTunnel(ServerTarget target) throws IOException {
        HelperClient h = helper;
        if (h == null || !snapshot.isRunning()) {
            throw new IOException("Tailnet is not connected");
        }
        TunnelDialer dialer = h.dialer();
        LocalTcpProxy proxy = new LocalTcpProxy(dialer, target.host(), target.port());

        // Persist port choice automatically when connecting.
        addOrSavePort(target.nodeId(), target.deviceLabel(), target.host(), target.port());

        ActiveTunnelSession.Session session = new ActiveTunnelSession.Session(
                target.profileId(),
                target.nodeId(),
                target.host(),
                target.port(),
                proxy,
                dialer
        );
        ActiveTunnelSession.set(session);
        return session;
    }

    public List<PeerInfo> getPeers() {
        return Collections.unmodifiableList(snapshot.peers());
    }

    private void applySnapshot(Snapshot next) {
        NodeState prevState = this.snapshot.state();
        this.snapshot = next;
        if (next.authUrl() != null && !next.authUrl().isBlank()) {
            this.lastAuthUrl = next.authUrl();
        }
        if (next.isRunning()) {
            this.lastAuthUrl = "";
            this.reconnectAttempt = 0;
            cancelReconnect();
            if (prevState != NodeState.RUNNING) {
                ioPool.execute(this::reapplyExposedPorts);
            }
        }
        Consumer<Snapshot> cb = this.stateListener;
        if (cb != null) {
            cb.accept(next);
        }
    }

    private void startStatusPolling() {
        ScheduledFuture<?> prev = pollTask;
        if (prev != null) prev.cancel(false);
        pollTask = scheduler.scheduleAtFixedRate(() -> {
            if (!shuttingDown.get() && helper != null) {
                refreshStatusBlocking();
            }
        }, 10, 15, TimeUnit.SECONDS);
    }

    private void scheduleReconnectIfAllowed() {
        if (shuttingDown.get()) return;
        TailnetProfile profile = config.getActiveProfile();
        if (!profile.isAutoReconnect()) return;

        NodeState st = snapshot.state();
        if (st == NodeState.NEEDS_LOGIN || st == NodeState.EXPIRED
                || st == NodeState.NEEDS_MACHINE_AUTH || st == NodeState.LOCKED) {
            return;
        }
        cancelReconnect();
        long delaySec = Math.min(60L, 3L << Math.min(reconnectAttempt++, 4));
        reconnectTask = scheduler.schedule(this::connectActiveProfileAsync, delaySec, TimeUnit.SECONDS);
    }

    private void cancelReconnect() {
        ScheduledFuture<?> prev = reconnectTask;
        if (prev != null) {
            prev.cancel(false);
            reconnectTask = null;
        }
    }

    private synchronized void disconnectInternal() {
        ScheduledFuture<?> poll = pollTask;
        if (poll != null) {
            poll.cancel(false);
            pollTask = null;
        }
        HelperClient h = helper;
        helper = null;
        if (h != null) {
            h.close();
        }
        ProfileLock lk = activeLock;
        activeLock = null;
        if (lk != null) {
            lk.close();
        }
    }

    @Override
    public void close() {
        shuttingDown.set(true);
        cancelReconnect();
        ActiveTunnelSession.clear();
        disconnectInternal();
        ioPool.shutdownNow();
        scheduler.shutdownNow();
    }

    private final class HelperListener implements HelperClient.EventListener {
        @Override
        public void onState(NodeState state, String authUrl, boolean expired) {
            if (authUrl != null && !authUrl.isBlank()) {
                lastAuthUrl = authUrl;
            }
            if (state == NodeState.RUNNING) {
                lastAuthUrl = "";
                reconnectAttempt = 0;
                cancelReconnect();
                ioPool.execute(TailnetService.this::reapplyExposedPorts);
                refreshStatusAndPingAsync();
                Snapshot prev = snapshot;
                applySnapshot(new Snapshot(state, state.name(), "", false, "", prev.self(), prev.peers()));
            } else {
                Snapshot prev = snapshot;
                applySnapshot(new Snapshot(state, state.name(), lastAuthUrl, expired,
                        expired ? "Tailscale session expired — please sign in again" : "",
                        prev.self(), prev.peers()));
            }
        }

        @Override
        public void onAuthUrl(String authUrl) {
            if (authUrl != null && !authUrl.isBlank()) {
                lastAuthUrl = authUrl;
                Consumer<Snapshot> cb = stateListener;
                if (cb != null) {
                    Snapshot prev = snapshot;
                    cb.accept(new Snapshot(prev.state(), prev.backendState(), authUrl, prev.expired(),
                            prev.errorMessage(), prev.self(), prev.peers()));
                }
            }
        }

        @Override
        public void onError(String message) {
            LOG.warn("Tailnet helper event error: {}", message);
        }

        @Override
        public void onExit() {
            if (!shuttingDown.get()) {
                disconnectInternal();
                applySnapshot(Snapshot.disconnected());
                scheduleReconnectIfAllowed();
            }
        }
    }
}

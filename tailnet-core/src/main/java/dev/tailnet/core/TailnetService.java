// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.core;

import dev.tailnet.core.config.ConfigStore;
import dev.tailnet.core.config.SavedDevice;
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

/**
 * Central coordinator for Tailnet profiles, sidecar lifecycle, OAuth/auth-key
 * authentication, key-expiry edge cases, saved device ports, and server probing.
 * Pure Java with no Minecraft dependencies.
 */
public final class TailnetService implements Closeable {
    private static final Logger LOG = LoggerFactory.getLogger("tailnet");
    private static final AtomicInteger IO_SEQ = new AtomicInteger(1);

    public record ServerTarget(
            String profileId,
            String nodeId,
            String deviceLabel,
            String host,
            int port,
            boolean online,
            boolean direct,
            String relay,
            boolean customPort,
            boolean savedManually
    ) {
        public String key() {
            return nodeId + ":" + port;
        }
    }

    private final ConfigStore configStore;
    private final TailnetConfig config;
    private final ExecutorService ioPool;
    private final ScheduledExecutorService scheduler;
    private final Map<String, PingResult> pingCache = new ConcurrentHashMap<>();
    private final AtomicBoolean connecting = new AtomicBoolean(false);
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

    private volatile Snapshot snapshot = Snapshot.disconnected();
    private volatile String lastAuthUrl = "";
    private volatile HelperClient helper;
    private volatile ProfileLock activeLock;
    private volatile ScheduledFuture<?> pollTask;
    private volatile ScheduledFuture<?> reconnectTask;
    private volatile int reconnectAttempt = 0;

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

    public PingResult getPing(ServerTarget target) {
        return pingCache.get(target.key());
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
                snapshot = Snapshot.locked("Profile '" + profile.getLabel() + "' is open in another Minecraft window");
                return;
            }
            activeLock = acquired.get();
            snapshot = new Snapshot(NodeState.STARTING, "Starting", "", false, "", null, List.of());

            Path binary = HelperExtractor.resolveHelper(config.getExternalHelperPath(), TailnetPaths.helperCacheDir());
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
                refreshStatusAndPingAsync();
            }
        } catch (IOException e) {
            LOG.warn("Failed to start Tailnet helper: {}", e.getMessage());
            disconnectInternal();
            snapshot = Snapshot.error(e.getMessage());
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
                    BrowserLauncher.openHttpUrl(url);
                }
                refreshStatusBlocking();
            } catch (IOException e) {
                LOG.warn("Interactive login failed: {}", e.getMessage());
                snapshot = Snapshot.error("Login failed: " + e.getMessage());
            }
        });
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
                snapshot = Snapshot.error("Auth key failed: " + e.getMessage());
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
                    pingCache.put(target.key(), PingResult.offline("Peer offline"));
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
     * Merges live online/visible tailnet peers (default port 25565) with locally saved
     * custom ports per (activeProfile, nodeId).
     */
    public List<ServerTarget> buildServerTargets() {
        String profileId = config.getActiveProfile().getId();
        Map<String, PeerInfo> liveById = new LinkedHashMap<>();
        for (PeerInfo p : snapshot.peers()) {
            liveById.put(p.id(), p);
        }

        List<ServerTarget> result = new ArrayList<>();
        Set<String> handledNodeIds = new LinkedHashSet<>();

        List<PeerInfo> sortedPeers = new ArrayList<>(liveById.values());
        sortedPeers.sort(Comparator
                .comparing(PeerInfo::online).reversed()
                .thenComparing(PeerInfo::displayName, String.CASE_INSENSITIVE_ORDER));

        for (PeerInfo peer : sortedPeers) {
            handledNodeIds.add(peer.id());
            String host = peer.preferredAddress();
            Optional<SavedDevice> savedOpt = config.findSavedDevice(profileId, peer.id());
            Set<Integer> ports = new LinkedHashSet<>();
            ports.add(SavedDevice.DEFAULT_PORT);
            if (savedOpt.isPresent()) {
                ports.addAll(savedOpt.get().getPorts());
            }
            for (int port : ports) {
                result.add(new ServerTarget(
                        profileId,
                        peer.id(),
                        savedOpt.map(SavedDevice::getLabel).orElse(peer.displayName()),
                        host,
                        port,
                        peer.online(),
                        peer.direct(),
                        peer.relay(),
                        port != SavedDevice.DEFAULT_PORT,
                        false
                ));
            }
        }

        for (SavedDevice dev : config.getSavedDevices()) {
            if (!profileId.equals(dev.getProfileId()) || handledNodeIds.contains(dev.getNodeId())) {
                continue;
            }
            for (int port : dev.getPorts()) {
                result.add(new ServerTarget(
                        profileId,
                        dev.getNodeId(),
                        dev.getLabel(),
                        dev.getHost(),
                        port,
                        snapshot.isRunning(),
                        false,
                        "",
                        port != SavedDevice.DEFAULT_PORT,
                        true
                ));
            }
        }
        return result;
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
        this.snapshot = next;
        if (next.authUrl() != null && !next.authUrl().isBlank()) {
            this.lastAuthUrl = next.authUrl();
        }
        if (next.isRunning()) {
            this.lastAuthUrl = "";
            this.reconnectAttempt = 0;
            cancelReconnect();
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
                refreshStatusAndPingAsync();
            } else {
                Snapshot prev = snapshot;
                snapshot = new Snapshot(state, state.name(), lastAuthUrl, expired,
                        expired ? "Tailscale session expired — please sign in again" : "",
                        prev.self(), prev.peers());
            }
        }

        @Override
        public void onAuthUrl(String authUrl) {
            if (authUrl != null && !authUrl.isBlank()) {
                lastAuthUrl = authUrl;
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
                snapshot = Snapshot.disconnected();
                scheduleReconnectIfAllowed();
            }
        }
    }
}

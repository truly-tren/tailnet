// SPDX-License-Identifier: AGPL-3.0-only
package main

import (
	"bufio"
	"context"
	"crypto/rand"
	"crypto/subtle"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/netip"
	"os"
	"os/signal"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"tailscale.com/client/local"
	"tailscale.com/ipn"
	"tailscale.com/tsnet"
)

const (
	tcpBufSize = 32 * 1024
	maxUDPMsg  = 65535
)

var (
	tcpBufPool = sync.Pool{
		New: func() any {
			b := make([]byte, tcpBufSize)
			return &b
		},
	}
	udpFramePool = sync.Pool{
		New: func() any {
			b := make([]byte, 2+maxUDPMsg)
			return &b
		},
	}
)

type request struct {
	Token       string `json:"token"`
	Op          string `json:"op"`
	ID          uint64 `json:"id,omitempty"`
	StateDir    string `json:"stateDir,omitempty"`
	Hostname    string `json:"hostname,omitempty"`
	ControlURL  string `json:"controlUrl,omitempty"`
	AuthKey     string `json:"authKey,omitempty"`
	Addr        string `json:"addr,omitempty"`
	Interactive bool   `json:"interactive,omitempty"`
	ListenPort  int    `json:"listenPort,omitempty"`
	TargetAddr  string `json:"targetAddr,omitempty"`
}

type response struct {
	Type    string          `json:"type"` // "reply" or "event"
	ID      uint64          `json:"id,omitempty"`
	OK      bool            `json:"ok,omitempty"`
	Error   string          `json:"error,omitempty"`
	Event   string          `json:"event,omitempty"`
	State   string          `json:"state,omitempty"`
	AuthURL string          `json:"authUrl,omitempty"`
	Expired bool            `json:"expired,omitempty"`
	Status  *statusSnapshot `json:"status,omitempty"`
}

type statusSnapshot struct {
	BackendState string      `json:"backendState"`
	AuthURL      string      `json:"authUrl,omitempty"`
	Expired      bool        `json:"expired"`
	Self         *peerEntry  `json:"self,omitempty"`
	Peers        []peerEntry `json:"peers"`
}

type peerEntry struct {
	ID                string   `json:"id"`
	Host              string   `json:"hostName"`
	DNSName           string   `json:"dnsName"`
	IPs               []string `json:"ips"`
	Online            bool     `json:"online"`
	Direct            bool     `json:"direct"`
	CurAddr           string   `json:"curAddr,omitempty"`
	Relay             string   `json:"relay,omitempty"`
	OS                string   `json:"os,omitempty"`
	Expired           bool     `json:"expired"`
	KeyExpiryEpochSec int64    `json:"keyExpiryEpochSec"`
	AllPortsAllowed   bool     `json:"allPortsAllowed"`
	AllowedTcpPorts   []int    `json:"allowedTcpPorts,omitempty"`
}

type daemon struct {
	token   []byte
	rootCtx context.Context
	cancel  context.CancelFunc

	mu          sync.Mutex
	server      *tsnet.Server
	localClient *local.Client
	watchCancel context.CancelFunc
	hadState    bool
	exposed     map[int]net.Listener

	ctrlMu      sync.Mutex
	ctrlEnc     *json.Encoder
	lastState   string
	lastAuthURL string

	stopped atomic.Bool
}

func main() {
	// Opt out of Tailscale log upload unconditionally before tsnet starts.
	_ = os.Setenv("TS_NO_LOGS_NO_SUPPORT", "true")

	tokenHex, err := randomTokenHex(32)
	if err != nil {
		fmt.Fprintf(os.Stderr, "tailnet-helper: failed to generate IPC token: %v\n", err)
		os.Exit(1)
	}

	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		fmt.Fprintf(os.Stderr, "tailnet-helper: failed to bind loopback socket: %v\n", err)
		os.Exit(1)
	}
	defer ln.Close()

	tcpAddr, ok := ln.Addr().(*net.TCPAddr)
	if !ok {
		fmt.Fprintf(os.Stderr, "tailnet-helper: unexpected listener address type\n")
		os.Exit(1)
	}

	ctx, cancel := context.WithCancel(context.Background())
	d := &daemon{
		token:   []byte(tokenHex),
		rootCtx: ctx,
		cancel:  cancel,
	}

	// Shut down cleanly on OS signals.
	sigCh := make(chan os.Signal, 2)
	signal.Notify(sigCh, os.Interrupt, syscall.SIGTERM)
	go func() {
		<-sigCh
		d.shutdown()
		_ = ln.Close()
	}()

	// Watchdog: when parent JVM exits or crashes, stdin reaches EOF.
	go func() {
		_, _ = io.Copy(io.Discard, os.Stdin)
		d.shutdown()
		_ = ln.Close()
	}()

	// Signal readiness to Java parent process.
	fmt.Fprintf(os.Stdout, "READY %d %s\n", tcpAddr.Port, tokenHex)
	_ = os.Stdout.Sync()

	for {
		conn, err := ln.Accept()
		if err != nil {
			if ctx.Err() != nil || d.stopped.Load() || errors.Is(err, net.ErrClosed) {
				break
			}
			continue
		}
		go d.handleConn(conn)
	}

	d.shutdown()
}

func randomTokenHex(nBytes int) (string, error) {
	b := make([]byte, nBytes)
	if _, err := rand.Read(b); err != nil {
		return "", err
	}
	return hex.EncodeToString(b), nil
}

func (d *daemon) handleConn(conn net.Conn) {
	defer conn.Close()
	if tc, ok := conn.(*net.TCPConn); ok {
		_ = tc.SetNoDelay(true)
	}

	// Require auth header line within 5 seconds.
	_ = conn.SetReadDeadline(time.Now().Add(5 * time.Second))
	br := bufio.NewReaderSize(conn, 8192)
	line, err := br.ReadBytes('\n')
	if err != nil {
		return
	}
	_ = conn.SetReadDeadline(time.Time{})

	var req request
	if err := json.Unmarshal(line, &req); err != nil {
		return
	}
	if subtle.ConstantTimeCompare([]byte(req.Token), d.token) != 1 {
		return
	}

	switch req.Op {
	case "control":
		d.serveControl(conn, br)
	case "tcp":
		d.serveTCPTunnel(conn, br, req.Addr)
	case "udp":
		d.serveUDPTunnel(conn, br, req.Addr)
	default:
		_ = json.NewEncoder(conn).Encode(response{Type: "reply", ID: req.ID, OK: false, Error: "unknown op"})
	}
}

func (d *daemon) serveControl(conn net.Conn, br *bufio.Reader) {
	d.ctrlMu.Lock()
	d.ctrlEnc = json.NewEncoder(conn)
	d.ctrlMu.Unlock()

	defer func() {
		d.ctrlMu.Lock()
		d.ctrlEnc = nil
		d.ctrlMu.Unlock()
	}()

	dec := json.NewDecoder(br)
	for {
		var req request
		if err := dec.Decode(&req); err != nil {
			return
		}
		if req.Token != "" && subtle.ConstantTimeCompare([]byte(req.Token), d.token) != 1 {
			d.writeReply(req.ID, false, "unauthorized", nil)
			return
		}

		switch req.Op {
		case "start":
			if err := d.startNode(req); err != nil {
				d.writeReply(req.ID, false, err.Error(), nil)
			} else {
				st, _ := d.fetchStatus()
				d.writeReply(req.ID, true, "", st)
			}
		case "login_interactive":
			url, err := d.loginInteractive()
			if err != nil {
				d.writeReply(req.ID, false, err.Error(), nil)
			} else {
				resp := response{Type: "reply", ID: req.ID, OK: true, AuthURL: url}
				d.writeJSON(resp)
			}
		case "login_authkey":
			if err := d.loginAuthKey(req.AuthKey); err != nil {
				d.writeReply(req.ID, false, err.Error(), nil)
			} else {
				d.writeReply(req.ID, true, "", nil)
			}
		case "logout":
			if err := d.logout(); err != nil {
				d.writeReply(req.ID, false, err.Error(), nil)
			} else {
				d.writeReply(req.ID, true, "", nil)
			}
		case "status":
			st, err := d.fetchStatus()
			if err != nil {
				d.writeReply(req.ID, false, err.Error(), nil)
			} else {
				d.writeReply(req.ID, true, "", st)
			}
		case "expose_tcp":
			if err := d.exposeTCP(req.ListenPort, req.TargetAddr); err != nil {
				d.writeReply(req.ID, false, err.Error(), nil)
			} else {
				d.writeReply(req.ID, true, "", nil)
			}
		case "unexpose_tcp":
			d.unexposeTCP(req.ListenPort)
			d.writeReply(req.ID, true, "", nil)
		case "stop":
			d.writeReply(req.ID, true, "", nil)
			go d.shutdown()
			return
		default:
			d.writeReply(req.ID, false, "unsupported control op: "+req.Op, nil)
		}
	}
}

func (d *daemon) startNode(req request) error {
	if strings.TrimSpace(req.StateDir) == "" {
		return errors.New("stateDir is required")
	}
	if err := os.MkdirAll(req.StateDir, 0o700); err != nil {
		return fmt.Errorf("create state dir: %w", err)
	}

	d.stopNodeLocked()

	d.mu.Lock()
	defer d.mu.Unlock()

	_, statErr := os.Stat(req.StateDir + string(os.PathSeparator) + "tailscaled.state")
	d.hadState = statErr == nil

	hostname := strings.TrimSpace(req.Hostname)
	if hostname == "" {
		hostname = "minecraft-tailnet"
	}

	srv := &tsnet.Server{
		Dir:        req.StateDir,
		Hostname:   hostname,
		ControlURL: strings.TrimSpace(req.ControlURL),
		AuthKey:    strings.TrimSpace(req.AuthKey),
		Ephemeral:  false,
		Logf:       func(string, ...any) {}, // Keep stdout/stderr clean; state events go over IPC.
	}

	if err := srv.Start(); err != nil {
		_ = srv.Close()
		return fmt.Errorf("tsnet start failed: %w", err)
	}

	lc, err := srv.LocalClient()
	if err != nil {
		_ = srv.Close()
		return fmt.Errorf("tsnet local client failed: %w", err)
	}

	watchCtx, watchCancel := context.WithCancel(d.rootCtx)
	d.server = srv
	d.localClient = lc
	d.watchCancel = watchCancel

	go d.watchIPN(watchCtx, lc)
	return nil
}

func (d *daemon) stopNodeLocked() {
	d.mu.Lock()
	wc := d.watchCancel
	srv := d.server
	exposed := d.exposed
	d.watchCancel = nil
	d.server = nil
	d.localClient = nil
	d.exposed = nil
	d.mu.Unlock()

	for _, ln := range exposed {
		_ = ln.Close()
	}
	if wc != nil {
		wc()
	}
	if srv != nil {
		_ = srv.Close()
	}

	d.ctrlMu.Lock()
	d.lastState = ""
	d.lastAuthURL = ""
	d.ctrlMu.Unlock()
}

func (d *daemon) watchIPN(ctx context.Context, lc *local.Client) {
	watcher, err := lc.WatchIPNBus(ctx, ipn.NotifyInitialState)
	if err != nil {
		d.writeEvent(response{Type: "event", Event: "error", Error: err.Error()})
		return
	}
	defer watcher.Close()

	for {
		n, err := watcher.Next()
		if err != nil {
			if ctx.Err() == nil && !d.stopped.Load() {
				d.writeEvent(response{Type: "event", Event: "error", Error: err.Error()})
			}
			return
		}

		if n.ErrMessage != nil && *n.ErrMessage != "" {
			d.writeEvent(response{Type: "event", Event: "error", Error: *n.ErrMessage})
		}

		if n.BrowseToURL != nil && *n.BrowseToURL != "" {
			url := *n.BrowseToURL
			d.ctrlMu.Lock()
			d.lastAuthURL = url
			d.ctrlMu.Unlock()
			d.writeEvent(response{Type: "event", Event: "auth_url", AuthURL: url})
		}

		if n.State != nil {
			stateName := n.State.String()
			d.ctrlMu.Lock()
			authURL := d.lastAuthURL
			if *n.State == ipn.Running {
				authURL = ""
				d.lastAuthURL = ""
			}
			d.lastState = stateName
			d.ctrlMu.Unlock()

			expired := false
			if *n.State == ipn.NeedsLogin {
				d.mu.Lock()
				expired = d.hadState
				d.mu.Unlock()
			}
			if *n.State == ipn.Running {
				d.mu.Lock()
				d.hadState = true
				d.mu.Unlock()
			}

			d.writeEvent(response{
				Type:    "event",
				Event:   "state",
				State:   stateName,
				AuthURL: authURL,
				Expired: expired,
			})
		}
	}
}

func (d *daemon) loginInteractive() (string, error) {
	d.mu.Lock()
	lc := d.localClient
	d.mu.Unlock()
	if lc == nil {
		return "", errors.New("node is not started")
	}

	ctx, cancel := context.WithTimeout(d.rootCtx, 15*time.Second)
	defer cancel()

	// Reuse a freshly issued URL if we already have one waiting.
	st, err := lc.StatusWithoutPeers(ctx)
	if err == nil && st.AuthURL != "" && st.BackendState == "NeedsLogin" {
		return st.AuthURL, nil
	}

	if err := lc.StartLoginInteractive(ctx); err != nil {
		return "", fmt.Errorf("start interactive login: %w", err)
	}

	// Briefly wait for BrowseToURL to arrive from WatchIPNBus or status.
	deadline := time.Now().Add(8 * time.Second)
	for time.Now().Before(deadline) {
		d.ctrlMu.Lock()
		url := d.lastAuthURL
		d.ctrlMu.Unlock()
		if url != "" {
			return url, nil
		}
		if st2, err2 := lc.StatusWithoutPeers(ctx); err2 == nil && st2.AuthURL != "" {
			return st2.AuthURL, nil
		}
		time.Sleep(150 * time.Millisecond)
	}
	return "", nil
}

func (d *daemon) loginAuthKey(authKey string) error {
	key := strings.TrimSpace(authKey)
	if key == "" {
		return errors.New("authKey is empty")
	}
	d.mu.Lock()
	lc := d.localClient
	d.mu.Unlock()
	if lc == nil {
		return errors.New("node is not started")
	}

	ctx, cancel := context.WithTimeout(d.rootCtx, 15*time.Second)
	defer cancel()

	return lc.Start(ctx, ipn.Options{AuthKey: key})
}

func (d *daemon) logout() error {
	d.mu.Lock()
	lc := d.localClient
	d.mu.Unlock()
	if lc == nil {
		return nil
	}

	ctx, cancel := context.WithTimeout(d.rootCtx, 10*time.Second)
	defer cancel()

	d.mu.Lock()
	d.hadState = false
	d.mu.Unlock()

	return lc.Logout(ctx)
}

func (d *daemon) fetchStatus() (*statusSnapshot, error) {
	d.mu.Lock()
	lc := d.localClient
	hadState := d.hadState
	d.mu.Unlock()

	if lc == nil {
		return &statusSnapshot{BackendState: "Stopped", Peers: []peerEntry{}}, nil
	}

	ctx, cancel := context.WithTimeout(d.rootCtx, 5*time.Second)
	defer cancel()

	st, err := lc.Status(ctx)
	if err != nil {
		return nil, err
	}

	now := time.Now()
	expired := false
	snap := &statusSnapshot{
		BackendState: st.BackendState,
		AuthURL:      st.AuthURL,
		Peers:        make([]peerEntry, 0, len(st.Peer)),
	}

	if st.Self != nil {
		var selfExp int64
		if st.Self.KeyExpiry != nil {
			selfExp = st.Self.KeyExpiry.Unix()
		}
		selfEntry := peerEntry{
			ID:                string(st.Self.ID),
			Host:              st.Self.HostName,
			DNSName:           strings.TrimSuffix(st.Self.DNSName, "."),
			IPs:               addrsToStrings(st.Self.TailscaleIPs),
			Online:            st.Self.Online,
			OS:                st.Self.OS,
			Expired:           st.Self.Expired || (st.Self.KeyExpiry != nil && now.After(*st.Self.KeyExpiry)),
			KeyExpiryEpochSec: selfExp,
			AllPortsAllowed:   true,
		}
		expired = selfEntry.Expired
		snap.Self = &selfEntry
	}
	if st.BackendState == "NeedsLogin" && hadState {
		expired = true
	}
	snap.Expired = expired

	for _, p := range st.Peer {
		if p == nil {
			continue
		}
		var peerExp int64
		if p.KeyExpiry != nil {
			peerExp = p.KeyExpiry.Unix()
		}
		// Tailscale does not expose remote peers' outbound ACL rules or listening ports
		// in PeerStatus, so default to allPortsAllowed=true (Java side shows :25565 + user custom ports).
		snap.Peers = append(snap.Peers, peerEntry{
			ID:                string(p.ID),
			Host:              p.HostName,
			DNSName:           strings.TrimSuffix(p.DNSName, "."),
			IPs:               addrsToStrings(p.TailscaleIPs),
			Online:            p.Online,
			Direct:            p.CurAddr != "",
			CurAddr:           p.CurAddr,
			Relay:             p.Relay,
			OS:                p.OS,
			Expired:           p.Expired || (p.KeyExpiry != nil && now.After(*p.KeyExpiry)),
			KeyExpiryEpochSec: peerExp,
			AllPortsAllowed:   true,
		})
	}
	return snap, nil
}

func (d *daemon) exposeTCP(listenPort int, targetAddr string) error {
	if listenPort < 1 || listenPort > 65535 {
		return errors.New("listenPort must be 1..65535")
	}
	target := strings.TrimSpace(targetAddr)
	if target == "" {
		return errors.New("targetAddr is required")
	}

	d.mu.Lock()
	srv := d.server
	if srv == nil {
		d.mu.Unlock()
		return errors.New("node not running")
	}
	if d.exposed == nil {
		d.exposed = make(map[int]net.Listener)
	}
	if old, ok := d.exposed[listenPort]; ok {
		_ = old.Close()
		delete(d.exposed, listenPort)
	}
	d.mu.Unlock()

	ln, err := srv.Listen("tcp", fmt.Sprintf(":%d", listenPort))
	if err != nil {
		return fmt.Errorf("tsnet listen :%d failed: %w", listenPort, err)
	}

	d.mu.Lock()
	if d.server != srv {
		d.mu.Unlock()
		_ = ln.Close()
		return errors.New("node restarted while binding listener")
	}
	if d.exposed == nil {
		d.exposed = make(map[int]net.Listener)
	}
	d.exposed[listenPort] = ln
	d.mu.Unlock()

	go func() {
		for {
			remote, err := ln.Accept()
			if err != nil {
				return
			}
			go forwardTCP(remote, target)
		}
	}()
	return nil
}

func (d *daemon) unexposeTCP(listenPort int) {
	d.mu.Lock()
	var ln net.Listener
	if d.exposed != nil {
		ln = d.exposed[listenPort]
		delete(d.exposed, listenPort)
	}
	d.mu.Unlock()
	if ln != nil {
		_ = ln.Close()
	}
}

func forwardTCP(remote net.Conn, targetAddr string) {
	defer remote.Close()
	localConn, err := net.DialTimeout("tcp", targetAddr, 5*time.Second)
	if err != nil {
		return
	}
	defer localConn.Close()

	var wg sync.WaitGroup
	wg.Add(2)
	go func() {
		defer wg.Done()
		bufPtr := tcpBufPool.Get().(*[]byte)
		defer tcpBufPool.Put(bufPtr)
		_, _ = io.CopyBuffer(localConn, remote, *bufPtr)
		if tc, ok := localConn.(*net.TCPConn); ok {
			_ = tc.CloseWrite()
		}
	}()
	go func() {
		defer wg.Done()
		bufPtr := tcpBufPool.Get().(*[]byte)
		defer tcpBufPool.Put(bufPtr)
		_, _ = io.CopyBuffer(remote, localConn, *bufPtr)
		if tc, ok := remote.(interface{ CloseWrite() error }); ok {
			_ = tc.CloseWrite()
		}
	}()
	wg.Wait()
}

func addrsToStrings(addrs []netip.Addr) []string {
	out := make([]string, 0, len(addrs))
	for _, a := range addrs {
		out = append(out, a.String())
	}
	return out
}

func (d *daemon) serveTCPTunnel(conn net.Conn, br *bufio.Reader, addr string) {
	if strings.TrimSpace(addr) == "" {
		_ = json.NewEncoder(conn).Encode(response{Type: "reply", OK: false, Error: "addr required"})
		return
	}

	d.mu.Lock()
	srv := d.server
	d.mu.Unlock()
	if srv == nil {
		_ = json.NewEncoder(conn).Encode(response{Type: "reply", OK: false, Error: "node not running"})
		return
	}

	dialCtx, cancel := context.WithTimeout(d.rootCtx, 10*time.Second)
	remote, err := srv.Dial(dialCtx, "tcp", addr)
	cancel()
	if err != nil {
		_ = json.NewEncoder(conn).Encode(response{Type: "reply", OK: false, Error: err.Error()})
		return
	}
	defer remote.Close()

	// Acknowledge tunnel open with a single newline-delimited JSON line, then stream raw bytes.
	if err := json.NewEncoder(conn).Encode(response{Type: "reply", OK: true}); err != nil {
		return
	}

	var wg sync.WaitGroup
	wg.Add(2)

	// Client -> remote (uses br so no pipelined bytes are lost).
	go func() {
		defer wg.Done()
		bufPtr := tcpBufPool.Get().(*[]byte)
		defer tcpBufPool.Put(bufPtr)
		_, _ = io.CopyBuffer(remote, br, *bufPtr)
		if tc, ok := remote.(interface{ CloseWrite() error }); ok {
			_ = tc.CloseWrite()
		}
	}()

	// Remote -> client.
	go func() {
		defer wg.Done()
		bufPtr := tcpBufPool.Get().(*[]byte)
		defer tcpBufPool.Put(bufPtr)
		_, _ = io.CopyBuffer(conn, remote, *bufPtr)
		if tc, ok := conn.(*net.TCPConn); ok {
			_ = tc.CloseWrite()
		}
	}()

	wg.Wait()
}

func (d *daemon) serveUDPTunnel(conn net.Conn, br *bufio.Reader, addr string) {
	if strings.TrimSpace(addr) == "" {
		_ = json.NewEncoder(conn).Encode(response{Type: "reply", OK: false, Error: "addr required"})
		return
	}

	d.mu.Lock()
	srv := d.server
	d.mu.Unlock()
	if srv == nil {
		_ = json.NewEncoder(conn).Encode(response{Type: "reply", OK: false, Error: "node not running"})
		return
	}

	dialCtx, cancel := context.WithTimeout(d.rootCtx, 10*time.Second)
	remote, err := srv.Dial(dialCtx, "udp", addr)
	cancel()
	if err != nil {
		_ = json.NewEncoder(conn).Encode(response{Type: "reply", OK: false, Error: err.Error()})
		return
	}
	defer remote.Close()

	if err := json.NewEncoder(conn).Encode(response{Type: "reply", OK: true}); err != nil {
		return
	}

	done := make(chan struct{})
	var closeOnce sync.Once
	signalDone := func() {
		closeOnce.Do(func() {
			close(done)
			_ = remote.Close()
			_ = conn.Close()
		})
	}

	// Client -> remote UDP (length-prefixed uint16 big-endian datagrams).
	go func() {
		defer signalDone()
		var lenBuf [2]byte
		bufPtr := udpFramePool.Get().(*[]byte)
		defer udpFramePool.Put(bufPtr)
		payload := (*bufPtr)[2:]

		for {
			if _, err := io.ReadFull(br, lenBuf[:]); err != nil {
				return
			}
			n := int(binary.BigEndian.Uint16(lenBuf[:]))
			if n == 0 || n > maxUDPMsg {
				return
			}
			if _, err := io.ReadFull(br, payload[:n]); err != nil {
				return
			}
			if _, err := remote.Write(payload[:n]); err != nil {
				return
			}
		}
	}()

	// Remote UDP -> client.
	go func() {
		defer signalDone()
		framePtr := udpFramePool.Get().(*[]byte)
		defer udpFramePool.Put(framePtr)
		frame := *framePtr

		for {
			n, err := remote.Read(frame[2:])
			if err != nil {
				return
			}
			if n == 0 || n > maxUDPMsg {
				continue
			}
			binary.BigEndian.PutUint16(frame[:2], uint16(n))
			if _, err := conn.Write(frame[:2+n]); err != nil {
				return
			}
		}
	}()

	<-done
}

func (d *daemon) writeReply(id uint64, ok bool, errMsg string, status *statusSnapshot) {
	d.writeJSON(response{Type: "reply", ID: id, OK: ok, Error: errMsg, Status: status})
}

func (d *daemon) writeEvent(ev response) {
	d.writeJSON(ev)
}

func (d *daemon) writeJSON(r response) {
	d.ctrlMu.Lock()
	enc := d.ctrlEnc
	if enc != nil {
		_ = enc.Encode(r)
	}
	d.ctrlMu.Unlock()
}

func (d *daemon) shutdown() {
	if !d.stopped.CompareAndSwap(false, true) {
		return
	}
	d.cancel()
	d.stopNodeLocked()
}

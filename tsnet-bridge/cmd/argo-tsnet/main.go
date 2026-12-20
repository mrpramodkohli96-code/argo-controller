package main

import (
	"bufio"
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"log"
	"net/http"
	"net/http/httputil"
	"net/url"
	"os"
	"os/signal"
	"strings"
	"sync"
	"syscall"
	"time"

	"tailscale.com/tsnet"
)

var emitMu sync.Mutex

func emit(v map[string]any) {
	emitMu.Lock()
	defer emitMu.Unlock()
	b, _ := json.Marshal(v)
	fmt.Println(string(b))
}

func main() {
	stateDir := flag.String("state-dir", "", "Persistent directory for tsnet state")
	hostname := flag.String("hostname", "argo-pc", "Tailnet device name")
	listenPort := flag.Int("listen-port", 8765, "Tailnet port to listen on")
	targetRaw := flag.String("target", "http://127.0.0.1:8765", "Local Argo server URL")
	authKey := flag.String("auth-key", os.Getenv("TS_AUTHKEY"), "Optional Tailscale auth key")
	flag.Parse()

	if *stateDir == "" {
		emit(map[string]any{"event": "error", "message": "state-dir is required"})
		os.Exit(1)
	}
	if err := os.MkdirAll(*stateDir, 0o700); err != nil {
		emit(map[string]any{"event": "error", "message": err.Error()})
		os.Exit(1)
	}
	targetURL, err := url.Parse(*targetRaw)
	if err != nil {
		emit(map[string]any{"event": "error", "message": "invalid target url: " + err.Error()})
		os.Exit(1)
	}

	// Silence noisy tsnet logs to stderr only so stdout stays pure JSON events
	log.SetOutput(os.Stderr)
	emit(map[string]any{"event": "starting", "hostname": *hostname})

	srv := &tsnet.Server{
		Dir:      *stateDir,
		Hostname: *hostname,
		AuthKey:  strings.TrimSpace(*authKey),
		Logf:     func(string, ...any) {},
	}
	defer srv.Close()

	// Watch auth URL / running status in background
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	// Exit cleanly if parent closes stdin or sends SIGINT/SIGTERM
	sigCh := make(chan os.Signal, 1)
	signal.Notify(sigCh, os.Interrupt, syscall.SIGTERM)
	go func() {
		<-sigCh
		cancel()
	}()
	go func() {
		sc := bufio.NewScanner(os.Stdin)
		for sc.Scan() {
			if strings.TrimSpace(sc.Text()) == "quit" {
				cancel()
				return
			}
		}
		// Keep running if stdin isn't piped; only exit on explicit quit or signal
	}()

	lc, err := srv.LocalClient()
	if err != nil {
		emit(map[string]any{"event": "error", "message": err.Error()})
		os.Exit(1)
	}

	go func() {
		lastAuth := ""
		lastIP := ""
		for {
			select {
			case <-ctx.Done():
				return
			default:
			}
			st, err := lc.Status(ctx)
			if err == nil && st != nil {
				if st.AuthURL != "" && st.AuthURL != lastAuth {
					lastAuth = st.AuthURL
					emit(map[string]any{"event": "auth_url", "url": st.AuthURL})
				}
				if st.BackendState == "Running" && len(st.TailscaleIPs) > 0 {
					ip := ""
					for _, a := range st.TailscaleIPs {
						if a.Is4() {
							ip = a.String()
							break
						}
					}
					if ip == "" {
						ip = st.TailscaleIPs[0].String()
					}
					if ip != lastIP {
						lastIP = ip
						dns := ""
						if st.Self != nil {
							dns = strings.TrimSuffix(st.Self.DNSName, ".")
						}
						emit(map[string]any{
							"event":    "running",
							"ip":       ip,
							"hostname": *hostname,
							"dns_name": dns,
							"url":      fmt.Sprintf("http://%s:%d", ip, *listenPort),
						})
					}
				}
			}
			time.Sleep(1500 * time.Millisecond)
		}
	}()

	ln, err := srv.Listen("tcp", fmt.Sprintf(":%d", *listenPort))
	if err != nil {
		emit(map[string]any{"event": "error", "message": "listen failed: " + err.Error()})
		os.Exit(1)
	}
	defer ln.Close()

	// ReverseProxy transparently proxies both REST HTTP and WebSocket upgrades
	proxy := httputil.NewSingleHostReverseProxy(targetURL)
	proxy.FlushInterval = -1 // immediate flush for live screen/camera/walkie-talkie streams
	httpSrv := &http.Server{Handler: proxy}

	go func() {
		<-ctx.Done()
		_ = httpSrv.Close()
		_ = ln.Close()
	}()

	if err := httpSrv.Serve(ln); err != nil && err != http.ErrServerClosed {
		emit(map[string]any{"event": "error", "message": err.Error()})
		os.Exit(1)
	}
}

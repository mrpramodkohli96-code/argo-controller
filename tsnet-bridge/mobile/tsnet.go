package tsnetbridge

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httputil"
	"net/url"
	"os"
	"strings"
	"sync"
	"time"

	"tailscale.com/tsnet"
)

type statusState struct {
	State    string `json:"state"`
	IP       string `json:"ip"`
	DNSName  string `json:"dns_name"`
	AuthURL  string `json:"auth_url"`
	LocalURL string `json:"local_url"`
	Target   string `json:"target"`
	Error    string `json:"error"`
}

var (
	mu       sync.Mutex
	srv      *tsnet.Server
	localLn  net.Listener
	httpSrv  *http.Server
	cancelFn context.CancelFunc
	curState = statusState{State: "stopped"}
	target   = ""
)

func setTargetAddr(addr string) string {
	clean := strings.TrimSpace(addr)
	clean = strings.TrimPrefix(strings.TrimPrefix(clean, "http://"), "https://")
	clean = strings.TrimPrefix(strings.TrimPrefix(clean, "ws://"), "wss://")
	if i := strings.IndexByte(clean, '/'); i >= 0 {
		clean = clean[:i]
	}
	return clean
}

// SetTarget updates the remote tailnet host:port that LocalProxyUrl forwards to.
func SetTarget(targetAddr string) {
	mu.Lock()
	defer mu.Unlock()
	target = setTargetAddr(targetAddr)
	curState.Target = target
}

// StatusJson returns the current embedded tsnet status as JSON.
func StatusJson() string {
	mu.Lock()
	defer mu.Unlock()
	b, _ := json.Marshal(curState)
	return string(b)
}

// LocalProxyUrl returns the in-app loopback URL (e.g. http://127.0.0.1:45123)
// that proxies HTTP + WebSockets through the embedded tailnet.
func LocalProxyUrl() string {
	mu.Lock()
	defer mu.Unlock()
	return curState.LocalURL
}

// Stop shuts down the embedded tsnet node and loopback proxy.
func Stop() {
	mu.Lock()
	c := cancelFn
	hs := httpSrv
	ln := localLn
	s := srv
	cancelFn = nil
	httpSrv = nil
	localLn = nil
	srv = nil
	curState = statusState{State: "stopped", Target: target}
	mu.Unlock()

	if c != nil {
		c()
	}
	if hs != nil {
		_ = hs.Close()
	}
	if ln != nil {
		_ = ln.Close()
	}
	if s != nil {
		_ = s.Close()
	}
}

// Start boots an app-only userspace Tailscale node (no Android VpnService / no VPN icon).
func Start(stateDir string, hostname string, authKey string, targetAddr string) error {
	Stop()

	if err := os.MkdirAll(stateDir, 0o700); err != nil {
		return err
	}
	if strings.TrimSpace(hostname) == "" {
		hostname = "argo-android"
	}
	cleanTarget := setTargetAddr(targetAddr)

	ts := &tsnet.Server{
		Dir:      stateDir,
		Hostname: strings.TrimSpace(hostname),
		AuthKey:  strings.TrimSpace(authKey),
		Logf:     func(string, ...any) {},
	}
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		_ = ts.Close()
		return err
	}
	localURL := fmt.Sprintf("http://127.0.0.1:%d", ln.Addr().(*net.TCPAddr).Port)

	ctx, cancel := context.WithCancel(context.Background())

	transport := &http.Transport{
		DialContext: ts.Dial,
	}
	proxy := &httputil.ReverseProxy{
		Transport:     transport,
		FlushInterval: -1,
		Director: func(req *http.Request) {
			mu.Lock()
			t := target
			mu.Unlock()
			if t == "" {
				return
			}
			u, err := url.Parse("http://" + t)
			if err != nil {
				return
			}
			req.URL.Scheme = u.Scheme
			req.URL.Host = u.Host
			req.Host = u.Host
		},
		ErrorHandler: func(w http.ResponseWriter, r *http.Request, e error) {
			w.WriteHeader(http.StatusBadGateway)
			_, _ = io.WriteString(w, "tsnet proxy error: "+e.Error())
		},
	}

	// Support WebSocket tunneling directly through ts.Dial (raw TCP upgrade pipe)
	handler := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.EqualFold(r.Header.Get("Upgrade"), "websocket") {
			handleWS(w, r, ts)
			return
		}
		proxy.ServeHTTP(w, r)
	})

	hs := &http.Server{Handler: handler}

	mu.Lock()
	srv = ts
	localLn = ln
	httpSrv = hs
	cancelFn = cancel
	target = cleanTarget
	curState = statusState{
		State:    "starting",
		LocalURL: localURL,
		Target:   cleanTarget,
	}
	mu.Unlock()

	go func() {
		if err := hs.Serve(ln); err != nil && err != http.ErrServerClosed {
			mu.Lock()
			curState.Error = err.Error()
			mu.Unlock()
		}
	}()

	go func() {
		if _, err := ts.Up(ctx); err != nil {
			mu.Lock()
			if ctx.Err() == nil {
				curState.State = "error"
				curState.Error = err.Error()
			}
			mu.Unlock()
		}
	}()

	go func() {
		lc, err := ts.LocalClient()
		if err != nil {
			return
		}
		for {
			select {
			case <-ctx.Done():
				return
			default:
			}
			st, err := lc.Status(ctx)
			if err == nil && st != nil {
				mu.Lock()
				if st.AuthURL != "" {
					curState.AuthURL = st.AuthURL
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
					curState.State = "running"
					curState.IP = ip
					curState.AuthURL = ""
					curState.Error = ""
					if st.Self != nil {
						curState.DNSName = strings.TrimSuffix(st.Self.DNSName, ".")
					}
				} else if st.AuthURL != "" {
					curState.State = "auth"
				}
				mu.Unlock()
			}
			time.Sleep(1500 * time.Millisecond)
		}
	}()

	return nil
}

func handleWS(w http.ResponseWriter, r *http.Request, ts *tsnet.Server) {
	mu.Lock()
	t := target
	mu.Unlock()
	if t == "" {
		http.Error(w, "no tsnet target configured", http.StatusBadGateway)
		return
	}
	upstream, err := ts.Dial(r.Context(), "tcp", t)
	if err != nil {
		http.Error(w, "tsnet ws dial failed: "+err.Error(), http.StatusBadGateway)
		return
	}
	defer upstream.Close()

	hj, ok := w.(http.Hijacker)
	if !ok {
		http.Error(w, "hijacking not supported", http.StatusInternalServerError)
		return
	}
	clientConn, _, err := hj.Hijack()
	if err != nil {
		return
	}
	defer clientConn.Close()

	r.Host = t
	if err := r.Write(upstream); err != nil {
		return
	}
	errCh := make(chan struct{}, 2)
	go func() {
		_, _ = io.Copy(upstream, clientConn)
		errCh <- struct{}{}
	}()
	go func() {
		_, _ = io.Copy(clientConn, upstream)
		errCh <- struct{}{}
	}()
	<-errCh
}

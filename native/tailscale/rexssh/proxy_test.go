package rexssh

import (
	"bufio"
	"bytes"
	"context"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"io"
	"net"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"
)

// Fake SOCKS5 proxy server for tests (#888).

type socksTarget struct {
	atyp byte
	addr string
}

type fakeSOCKS5 struct {
	t    *testing.T
	ln   net.Listener
	port int

	mu             sync.Mutex
	requireAuth    bool
	user, pass     string
	replyCode        byte
	hangAt           string // "", "greeting", "auth", "connect"
	rawReply         []byte
	bndReply         []byte        // optional custom 200 reply bytes (starting from ATYP) for BND.ADDR tests
	negotiateTimeout time.Duration // if > 0, closes idle connection waiting for RFC 1929 auth after this duration
	alias            map[string]string
	accepted         int
	closed         int
	methodsOffered [][]byte
	authSent       []string
	targets        []socksTarget
	conns          []net.Conn
}

func newFakeSOCKS5(t *testing.T) *fakeSOCKS5 {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	f := &fakeSOCKS5{
		t:     t,
		ln:    ln,
		port:  ln.Addr().(*net.TCPAddr).Port,
		alias: map[string]string{},
	}
	go f.serve()
	t.Cleanup(func() {
		ln.Close()
		f.mu.Lock()
		conns := append([]net.Conn(nil), f.conns...)
		f.mu.Unlock()
		for _, c := range conns {
			c.Close()
		}
	})
	return f
}

func (f *fakeSOCKS5) hostPort() string { return net.JoinHostPort("127.0.0.1", strconv.Itoa(f.port)) }

func (f *fakeSOCKS5) json(scheme, username string) string {
	b, err := json.Marshal(struct {
		Scheme   string `json:"scheme"`
		Host     string `json:"host"`
		Port     int    `json:"port"`
		Username string `json:"username"`
	}{scheme, "127.0.0.1", f.port, username})
	if err != nil {
		panic(err)
	}
	return string(b)
}

func (f *fakeSOCKS5) set(fn func(*fakeSOCKS5)) {
	f.mu.Lock()
	defer f.mu.Unlock()
	fn(f)
}

func (f *fakeSOCKS5) stats() (accepted, closed int, methods [][]byte, auth []string, targets []socksTarget) {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.accepted, f.closed, append([][]byte(nil), f.methodsOffered...), append([]string(nil), f.authSent...), append([]socksTarget(nil), f.targets...)
}

func (f *fakeSOCKS5) serve() {
	for {
		c, err := f.ln.Accept()
		if err != nil {
			return
		}
		f.mu.Lock()
		f.accepted++
		f.conns = append(f.conns, c)
		f.mu.Unlock()
		go f.handle(c)
	}
}

func (f *fakeSOCKS5) handle(c net.Conn) {
	defer func() {
		c.Close()
		f.mu.Lock()
		f.closed++
		f.mu.Unlock()
	}()
	f.mu.Lock()
	requireAuth, wantUser, wantPass := f.requireAuth, f.user, f.pass
	replyCode, hangAt, rawReply := f.replyCode, f.hangAt, append([]byte(nil), f.rawReply...)
	bndReply, negTimeout := append([]byte(nil), f.bndReply...), f.negotiateTimeout
	alias := make(map[string]string, len(f.alias))
	for k, v := range f.alias {
		alias[k] = v
	}
	f.mu.Unlock()

	var hdr [2]byte
	if _, err := io.ReadFull(c, hdr[:]); err != nil {
		return
	}
	if hdr[0] != 0x05 {
		return
	}
	methods := make([]byte, hdr[1])
	if _, err := io.ReadFull(c, methods); err != nil {
		return
	}
	f.mu.Lock()
	f.methodsOffered = append(f.methodsOffered, append([]byte(nil), methods...))
	f.mu.Unlock()

	if len(rawReply) > 0 {
		_, _ = c.Write(rawReply)
		return
	}
	if hangAt == "greeting" {
		_, _ = io.Copy(io.Discard, c)
		return
	}

	chosen := byte(0xff)
	if requireAuth {
		if bytes.IndexByte(methods, 0x02) >= 0 {
			chosen = 0x02
		}
	} else if bytes.IndexByte(methods, 0x00) >= 0 {
		chosen = 0x00
	}
	if _, err := c.Write([]byte{0x05, chosen}); err != nil {
		return
	}
	if chosen == 0xff {
		return
	}

	if chosen == 0x02 {
		if negTimeout > 0 {
			_ = c.SetReadDeadline(time.Now().Add(negTimeout))
		}
		var authHdr [2]byte
		if _, err := io.ReadFull(c, authHdr[:]); err != nil {
			return
		}
		if negTimeout > 0 {
			_ = c.SetReadDeadline(time.Time{})
		}
		if authHdr[0] != 0x01 {
			return
		}
		u := make([]byte, authHdr[1])
		if _, err := io.ReadFull(c, u); err != nil {
			return
		}
		var plen [1]byte
		if _, err := io.ReadFull(c, plen[:]); err != nil {
			return
		}
		pw := make([]byte, plen[0])
		if _, err := io.ReadFull(c, pw); err != nil {
			return
		}
		f.mu.Lock()
		f.authSent = append(f.authSent, string(u)+":"+string(pw))
		f.mu.Unlock()
		if hangAt == "auth" {
			_, _ = io.Copy(io.Discard, c)
			return
		}
		if string(u) != wantUser || string(pw) != wantPass {
			_, _ = c.Write([]byte{0x01, 0x01})
			return
		}
		if _, err := c.Write([]byte{0x01, 0x00}); err != nil {
			return
		}
	}

	var reqHdr [4]byte
	if _, err := io.ReadFull(c, reqHdr[:]); err != nil {
		return
	}
	if reqHdr[0] != 0x05 || reqHdr[1] != 0x01 {
		return
	}
	var host string
	switch reqHdr[3] {
	case 0x01:
		var ip [4]byte
		if _, err := io.ReadFull(c, ip[:]); err != nil {
			return
		}
		host = net.IP(ip[:]).String()
	case 0x04:
		var ip [16]byte
		if _, err := io.ReadFull(c, ip[:]); err != nil {
			return
		}
		host = net.IP(ip[:]).String()
	case 0x03:
		var n [1]byte
		if _, err := io.ReadFull(c, n[:]); err != nil {
			return
		}
		dom := make([]byte, n[0])
		if _, err := io.ReadFull(c, dom); err != nil {
			return
		}
		host = string(dom)
	default:
		return
	}
	var pb [2]byte
	if _, err := io.ReadFull(c, pb[:]); err != nil {
		return
	}
	port := int(binary.BigEndian.Uint16(pb[:]))
	dest := net.JoinHostPort(host, strconv.Itoa(port))
	f.mu.Lock()
	f.targets = append(f.targets, socksTarget{atyp: reqHdr[3], addr: dest})
	f.mu.Unlock()

	if hangAt == "connect" {
		_, _ = io.Copy(io.Discard, c)
		return
	}
	if replyCode != 0 {
		_, _ = c.Write([]byte{0x05, replyCode, 0x00, 0x01, 0, 0, 0, 0, 0, 0})
		return
	}
	dialAddr := dest
	if mapped, ok := alias[dest]; ok {
		dialAddr = mapped
	}
	up, err := net.DialTimeout("tcp", dialAddr, 5*time.Second)
	if err != nil {
		_, _ = c.Write([]byte{0x05, 0x05, 0x00, 0x01, 0, 0, 0, 0, 0, 0})
		return
	}
	defer up.Close()
	reply := []byte{0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0, 0}
	if len(bndReply) > 0 {
		reply = append([]byte{0x05, 0x00, 0x00}, bndReply...)
	}
	if _, err := c.Write(reply); err != nil {
		return
	}
	pipeBoth(c, up)
}

// Fake HTTP CONNECT proxy server for tests (#888).

type httpConnectReq struct {
	requestLine string
	target      string
	hostHeader  string
	proxyAuth   string
}

type fakeHTTPProxy struct {
	t    *testing.T
	ln   net.Listener
	port int

	mu          sync.Mutex
	requireAuth bool
	user, pass  string
	statusLine  string // overrides response when set, e.g. "HTTP/1.1 403 Forbidden"
	rawReply    []byte // non-CONNECT / raw bytes response
	hang        bool
	alias       map[string]string
	accepted    int
	closed      int
	requests    []httpConnectReq
	conns       []net.Conn
}

func newFakeHTTPProxy(t *testing.T) *fakeHTTPProxy {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	f := &fakeHTTPProxy{
		t:     t,
		ln:    ln,
		port:  ln.Addr().(*net.TCPAddr).Port,
		alias: map[string]string{},
	}
	go f.serve()
	t.Cleanup(func() {
		ln.Close()
		f.mu.Lock()
		conns := append([]net.Conn(nil), f.conns...)
		f.mu.Unlock()
		for _, c := range conns {
			c.Close()
		}
	})
	return f
}

func (f *fakeHTTPProxy) hostPort() string { return net.JoinHostPort("127.0.0.1", strconv.Itoa(f.port)) }

func (f *fakeHTTPProxy) json(username string) string {
	b, err := json.Marshal(struct {
		Scheme   string `json:"scheme"`
		Host     string `json:"host"`
		Port     int    `json:"port"`
		Username string `json:"username"`
	}{"http", "127.0.0.1", f.port, username})
	if err != nil {
		panic(err)
	}
	return string(b)
}

func (f *fakeHTTPProxy) set(fn func(*fakeHTTPProxy)) {
	f.mu.Lock()
	defer f.mu.Unlock()
	fn(f)
}

func (f *fakeHTTPProxy) stats() (accepted, closed int, reqs []httpConnectReq) {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.accepted, f.closed, append([]httpConnectReq(nil), f.requests...)
}

func (f *fakeHTTPProxy) serve() {
	for {
		c, err := f.ln.Accept()
		if err != nil {
			return
		}
		f.mu.Lock()
		f.accepted++
		f.conns = append(f.conns, c)
		f.mu.Unlock()
		go f.handle(c)
	}
}

func (f *fakeHTTPProxy) handle(c net.Conn) {
	defer func() {
		c.Close()
		f.mu.Lock()
		f.closed++
		f.mu.Unlock()
	}()
	f.mu.Lock()
	requireAuth, wantUser, wantPass := f.requireAuth, f.user, f.pass
	statusLine, rawReply, hang := f.statusLine, append([]byte(nil), f.rawReply...), f.hang
	alias := make(map[string]string, len(f.alias))
	for k, v := range f.alias {
		alias[k] = v
	}
	f.mu.Unlock()

	br := bufio.NewReader(c)
	reqLine, err := br.ReadString('\n')
	if err != nil {
		return
	}
	reqLine = strings.TrimRight(reqLine, "\r\n")
	parts := strings.Split(reqLine, " ")
	var target string
	if len(parts) == 3 && parts[0] == "CONNECT" {
		target = parts[1]
	}
	var hostHdr, authHdr string
	for {
		line, err := br.ReadString('\n')
		if err != nil {
			return
		}
		line = strings.TrimRight(line, "\r\n")
		if line == "" {
			break
		}
		k, v, ok := strings.Cut(line, ":")
		if !ok {
			continue
		}
		switch strings.ToLower(strings.TrimSpace(k)) {
		case "host":
			hostHdr = strings.TrimSpace(v)
		case "proxy-authorization":
			authHdr = strings.TrimSpace(v)
		}
	}
	f.mu.Lock()
	f.requests = append(f.requests, httpConnectReq{
		requestLine: reqLine,
		target:      target,
		hostHeader:  hostHdr,
		proxyAuth:   authHdr,
	})
	f.mu.Unlock()

	if hang {
		_, _ = io.Copy(io.Discard, c)
		return
	}
	if len(rawReply) > 0 {
		_, _ = c.Write(rawReply)
		return
	}
	if statusLine != "" {
		_, _ = io.WriteString(c, statusLine+"\r\n\r\n")
		return
	}
	if requireAuth {
		want := "Basic " + base64.StdEncoding.EncodeToString([]byte(wantUser+":"+wantPass))
		if authHdr != want {
			_, _ = io.WriteString(c, "HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"test\"\r\n\r\n")
			return
		}
	}
	if target == "" {
		_, _ = io.WriteString(c, "HTTP/1.1 405 Method Not Allowed\r\n\r\n")
		return
	}
	dialAddr := target
	if mapped, ok := alias[target]; ok {
		dialAddr = mapped
	}
	up, err := net.DialTimeout("tcp", dialAddr, 5*time.Second)
	if err != nil {
		_, _ = io.WriteString(c, "HTTP/1.1 502 Bad Gateway\r\n\r\n")
		return
	}
	defer up.Close()
	if _, err := io.WriteString(c, "HTTP/1.1 200 Connection Established\r\n\r\n"); err != nil {
		return
	}
	pipeBoth(c, up)
}

func pipeBoth(a, b net.Conn) {
	done := make(chan struct{}, 2)
	cp := func(dst, src net.Conn) {
		_, _ = io.Copy(dst, src)
		if tc, ok := dst.(*net.TCPConn); ok {
			_ = tc.CloseWrite()
		}
		done <- struct{}{}
	}
	go cp(a, b)
	go cp(b, a)
	<-done
	<-done
}

// closedTCPPort returns a 127.0.0.1:port nobody listens on.
func closedTCPPort(t *testing.T) int {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	port := ln.Addr().(*net.TCPAddr).Port
	ln.Close()
	return port
}

func TestSOCKS5NoAuthTunnelsAndResolvesHostnameOnProxy(t *testing.T) {
	for _, scheme := range []string{"socks5", "socks5h"} {
		t.Run(scheme, func(t *testing.T) {
			srv := newTestServer(t)
			srv.install("rex")
			proxy := newFakeSOCKS5(t)
			// An unresolvable domain: local DNS resolution would fail; only sending ATYP 0x03 to the proxy succeeds.
			const domainTarget = "ssh://rex@target.invalid:2222"
			proxy.set(func(f *fakeSOCKS5) { f.alias["target.invalid:2222"] = hostPort(srv) })

			a := trusting()
			p := newTestPool(t, t.TempDir(), a)
			mustSetRoute(t, p, domainTarget, record(proxy.json(scheme, "")))

			roundTrip(t, mustOpen(t, p, domainTarget), srv, "through "+scheme)

			accepted, _, methods, auth, targets := proxy.stats()
			if accepted != 1 {
				t.Fatalf("proxy accepted %d connections, want 1", accepted)
			}
			// No username: only NO AUTH (0x00) was offered, no auth sub-negotiation ran, no password question asked.
			if len(methods) != 1 || !bytes.Equal(methods[0], []byte{0x00}) {
				t.Errorf("methods offered = %x, want [00]", methods)
			}
			if len(auth) != 0 {
				t.Errorf("auth sent = %q, want none", auth)
			}
			if got := a.count("proxy_password"); got != 0 {
				t.Errorf("proxy_password questions = %d, want 0", got)
			}
			// Target hostname sent as DOMAINNAME (0x03), never pre-resolved locally.
			if len(targets) != 1 || targets[0].atyp != 0x03 || targets[0].addr != "target.invalid:2222" {
				t.Errorf("targets = %+v, want [{atyp:3 addr:target.invalid:2222}]", targets)
			}
		})
	}
}

func TestSOCKS5UsernamePasswordAsksOnceAndAuthsOnlyWhenNeeded(t *testing.T) {
	srv := newTestServer(t)
	srv.install("rex")
	proxy := newFakeSOCKS5(t)
	proxy.set(func(f *fakeSOCKS5) {
		f.requireAuth = true
		f.user = "corp"
		f.pass = "proxy-secret"
	})

	a := &asker{fn: func(q Question) (string, bool) {
		switch q.Kind {
		case "hostkey":
			return "trust", true
		case "proxy_password":
			return "proxy-secret", true
		}
		return "", false
	}}
	p := newTestPool(t, t.TempDir(), a)
	mustSetRoute(t, p, srv.locator(), record(proxy.json("socks5", "corp")))

	roundTrip(t, mustOpen(t, p, srv.locator()), srv, "through authenticated socks5")

	accepted, closed, methods, auth, targets := proxy.stats()
	// Two connections: probe greeting closes before asking the user, then a fresh TCP connection authenticates and connects (P2-2).
	if accepted != 2 || closed < 1 || len(methods) != 2 || !bytes.Equal(methods[0], []byte{0x00, 0x02}) || !bytes.Equal(methods[1], []byte{0x00, 0x02}) {
		t.Errorf("accepted=%d closed=%d methods=%x, want 2 connections each offering [00 02]", accepted, closed, methods)
	}
	if !equalStrings(auth, []string{"corp:proxy-secret"}) {
		t.Errorf("auth sent = %q, want [corp:proxy-secret]", auth)
	}
	if len(targets) != 1 || targets[0].addr != hostPort(srv) {
		t.Errorf("targets = %+v, want [%s]", targets, hostPort(srv))
	}
	// The proxy_password question was asked once with the expected wording and fields.
	var pwQuestions []Question
	for _, q := range a.questions() {
		if q.Kind == "proxy_password" {
			pwQuestions = append(pwQuestions, q)
		}
	}
	if len(pwQuestions) != 1 {
		t.Fatalf("proxy_password questions = %d, want 1", len(pwQuestions))
	}
	q := pwQuestions[0]
	wantText := "Enter the proxy password for corp on " + proxy.hostPort() + "."
	if q.Target != srv.locator() || q.Text != wantText || q.Echo || q.Retry || q.LoginID != 0 {
		t.Errorf("proxy_password question = %+v, want target=%s text=%q echo=false retry=false loginID=0", q, srv.locator(), wantText)
	}

	// When the server does not require auth (selects 0x00), no password question is asked even if a username is set.
	p.Forget(srv.locator())
	openProxy := newFakeSOCKS5(t)
	aNoAuth := trusting()
	p2 := newTestPool(t, t.TempDir(), aNoAuth)
	mustSetRoute(t, p2, srv.locator(), record(openProxy.json("socks5", "corp")))
	roundTrip(t, mustOpen(t, p2, srv.locator()), srv, "open socks5 with username")
	if got := aNoAuth.count("proxy_password"); got != 0 {
		t.Errorf("open proxy with username asked proxy_password %d times, want 0", got)
	}
	_, _, _, openAuth, _ := openProxy.stats()
	if len(openAuth) != 0 {
		t.Errorf("open proxy got auth %q, want none", openAuth)
	}
}

func TestSOCKS5WrongPasswordAndAuthRequiredErrorsNameProxyAndNeverPassword(t *testing.T) {
	srv := newTestServer(t)
	srv.install("rex")
	proxy := newFakeSOCKS5(t)
	proxy.set(func(f *fakeSOCKS5) {
		f.requireAuth = true
		f.user = "corp"
		f.pass = "right-pass"
	})

	// Wrong password: asked once, fails with password_refused naming proxy, never containing the password.
	const wrongPass = "wrong-secret-999"
	a := &asker{fn: func(q Question) (string, bool) {
		if q.Kind == "proxy_password" {
			return wrongPass, true
		}
		return "trust", q.Kind == "hostkey"
	}}
	p := newTestPool(t, t.TempDir(), a)
	mustSetRoute(t, p, srv.locator(), record(proxy.json("socks5", "corp")))

	_, err := p.Open(ctxFor(t, 10*time.Second), srv.locator())
	e := asError(t, err)
	if e.Code != "password_refused" {
		t.Fatalf("wrong password error = %+v, want password_refused", *e)
	}
	if !strings.Contains(e.Sentence, proxy.hostPort()) || !strings.Contains(e.Sentence, "corp") {
		t.Errorf("sentence %q should name proxy %s and user corp", e.Sentence, proxy.hostPort())
	}
	if strings.Contains(e.Sentence, wrongPass) || strings.Contains(e.Sentence, "right-pass") {
		t.Errorf("sentence %q leaked a password", e.Sentence)
	}
	if got := a.count("proxy_password"); got != 1 {
		t.Errorf("proxy_password questions = %d, want 1", got)
	}
	if srv.Logins() != 0 {
		t.Errorf("target received %d logins, want 0", srv.Logins())
	}
	// The next prompt after a proxy auth rejection carries Retry=true (P3-5).
	_, _ = p.Open(ctxFor(t, 10*time.Second), srv.locator())
	qs := a.questions()
	if len(qs) != 2 || !qs[1].Retry {
		t.Errorf("second proxy_password question = %+v, want Retry=true after proxy rejection", qs)
	}

	// Empty username against an auth-requiring proxy: sends no auth, fails naming proxy, asks no password.
	p2 := newTestPool(t, t.TempDir(), a)
	mustSetRoute(t, p2, srv.locator(), record(proxy.json("socks5", "")))
	_, err = p2.Open(ctxFor(t, 10*time.Second), srv.locator())
	e = asError(t, err)
	if e.Code != "password_refused" || !strings.Contains(e.Sentence, proxy.hostPort()) {
		t.Fatalf("empty username error = %+v, want password_refused naming %s", *e, proxy.hostPort())
	}
	if got := a.count("proxy_password"); got != 2 {
		t.Errorf("empty username asked proxy_password (total %d, want still 2)", got)
	}
}

func TestSOCKS5CancelDeclineAndRefusal(t *testing.T) {
	srv := newTestServer(t)
	srv.install("rex")
	proxy := newFakeSOCKS5(t)
	proxy.set(func(f *fakeSOCKS5) { f.requireAuth = true; f.user = "corp"; f.pass = "pw" })

	// User cancels the proxy password question.
	cancelAsker := &asker{fn: func(q Question) (string, bool) { return answerCancel, false }}
	p := newTestPool(t, t.TempDir(), cancelAsker)
	mustSetRoute(t, p, srv.locator(), record(proxy.json("socks5", "corp")))
	_, err := p.Open(ctxFor(t, 10*time.Second), srv.locator())
	if e := asError(t, err); e.Code != "declined" || !strings.Contains(e.Sentence, "canceled") {
		t.Fatalf("cancel error = %+v, want declined/canceled", *e)
	}

	// Velo declines the proxy password question (nil asker).
	p2 := newTestPool(t, t.TempDir(), nil)
	mustSetRoute(t, p2, srv.locator(), record(proxy.json("socks5", "corp")))
	_, err = p2.Open(ctxFor(t, 10*time.Second), srv.locator())
	if e := asError(t, err); e.Code != "declined" || strings.Contains(e.Sentence, "canceled") {
		t.Fatalf("decline error = %+v, want declined without canceled", *e)
	}

	// Proxy refuses CONNECT with REP=0x02 (ruleset) or sends malformed bytes.
	refuseProxy := newFakeSOCKS5(t)
	refuseProxy.set(func(f *fakeSOCKS5) { f.replyCode = 0x02 })
	p3 := newTestPool(t, t.TempDir(), trusting())
	mustSetRoute(t, p3, srv.locator(), record(refuseProxy.json("socks5", "")))
	_, err = p3.Open(ctxFor(t, 10*time.Second), srv.locator())
	if e := asError(t, err); e.Code != "unreachable" || !strings.Contains(e.Sentence, refuseProxy.hostPort()) || !strings.Contains(e.Sentence, "ruleset") {
		t.Fatalf("ruleset error = %+v, want unreachable naming proxy and ruleset", *e)
	}

	badProxy := newFakeSOCKS5(t)
	badProxy.set(func(f *fakeSOCKS5) { f.rawReply = []byte("NOT-SOCKS") })
	p4 := newTestPool(t, t.TempDir(), trusting())
	mustSetRoute(t, p4, srv.locator(), record(badProxy.json("socks5", "")))
	_, err = p4.Open(ctxFor(t, 10*time.Second), srv.locator())
	if e := asError(t, err); e.Code != "unreachable" || !strings.Contains(e.Sentence, badProxy.hostPort()) {
		t.Fatalf("bad socks5 error = %+v, want unreachable naming proxy", *e)
	}
}

func TestHTTPConnect200TunnelsAndChecksHeaders(t *testing.T) {
	srv := newTestServer(t)
	srv.install("rex")
	proxy := newFakeHTTPProxy(t)
	// Unresolvable domain proves HTTP CONNECT sends the hostname directly without local DNS lookup.
	const domainTarget = "ssh://rex@target.invalid:2222"
	proxy.set(func(f *fakeHTTPProxy) { f.alias["target.invalid:2222"] = hostPort(srv) })

	a := trusting()
	p := newTestPool(t, t.TempDir(), a)
	mustSetRoute(t, p, domainTarget, record(proxy.json("")))

	roundTrip(t, mustOpen(t, p, domainTarget), srv, "through http connect")

	_, _, reqs := proxy.stats()
	if len(reqs) != 1 {
		t.Fatalf("requests = %d, want 1", len(reqs))
	}
	if reqs[0].requestLine != "CONNECT target.invalid:2222 HTTP/1.1" {
		t.Errorf("request line = %q, want CONNECT target.invalid:2222 HTTP/1.1", reqs[0].requestLine)
	}
	if reqs[0].hostHeader != "target.invalid:2222" {
		t.Errorf("Host header = %q, want target.invalid:2222", reqs[0].hostHeader)
	}
	if reqs[0].proxyAuth != "" {
		t.Errorf("Proxy-Authorization = %q, want empty", reqs[0].proxyAuth)
	}
	if got := a.count("proxy_password"); got != 0 {
		t.Errorf("proxy_password questions = %d, want 0", got)
	}
}

func TestHTTPConnectBasicAuth407And403AndNonConnectErrors(t *testing.T) {
	srv := newTestServer(t)
	srv.install("rex")

	// 407 challenge -> asks proxy_password once -> sends exact Proxy-Authorization: Basic -> 200 tunnels.
	authProxy := newFakeHTTPProxy(t)
	authProxy.set(func(f *fakeHTTPProxy) {
		f.requireAuth = true
		f.user = "alice"
		f.pass = "http-secret"
	})
	a := &asker{fn: func(q Question) (string, bool) {
		if q.Kind == "proxy_password" {
			return "http-secret", true
		}
		return "trust", q.Kind == "hostkey"
	}}
	p := newTestPool(t, t.TempDir(), a)
	mustSetRoute(t, p, srv.locator(), record(authProxy.json("alice")))
	roundTrip(t, mustOpen(t, p, srv.locator()), srv, "through authenticated http proxy")

	_, _, reqs := authProxy.stats()
	if len(reqs) != 2 {
		t.Fatalf("requests = %d, want 2 (challenge + authenticated)", len(reqs))
	}
	wantAuth := "Basic " + base64.StdEncoding.EncodeToString([]byte("alice:http-secret"))
	if reqs[0].proxyAuth != "" || reqs[1].proxyAuth != wantAuth {
		t.Errorf("Proxy-Authorization headers = [%q, %q], want [\"\", %q]", reqs[0].proxyAuth, reqs[1].proxyAuth, wantAuth)
	}
	if reqs[1].hostHeader != hostPort(srv) || reqs[1].requestLine != "CONNECT "+hostPort(srv)+" HTTP/1.1" {
		t.Errorf("authenticated request = %+v", reqs[1])
	}
	if got := a.count("proxy_password"); got != 1 {
		t.Errorf("proxy_password questions = %d, want 1", got)
	}

	// Wrong password on HTTP 407: asked once, fails naming proxy and 407, never leaking password.
	const wrongPass = "bad-http-pass-42"
	wrongAsker := &asker{fn: func(q Question) (string, bool) { return wrongPass, q.Kind == "proxy_password" }}
	pWrong := newTestPool(t, t.TempDir(), wrongAsker)
	mustSetRoute(t, pWrong, srv.locator(), record(authProxy.json("alice")))
	_, err := pWrong.Open(ctxFor(t, 10*time.Second), srv.locator())
	e := asError(t, err)
	if e.Code != "password_refused" || !strings.Contains(e.Sentence, authProxy.hostPort()) || !strings.Contains(e.Sentence, "407") {
		t.Fatalf("HTTP 407 wrong password = %+v, want password_refused naming proxy and 407", *e)
	}
	if strings.Contains(e.Sentence, wrongPass) || strings.Contains(e.Sentence, "http-secret") {
		t.Errorf("sentence %q leaked password", e.Sentence)
	}
	if got := wrongAsker.count("proxy_password"); got != 1 {
		t.Errorf("proxy_password questions = %d, want 1", got)
	}
	// Next prompt after HTTP 407 rejection carries Retry=true (P3-5).
	_, _ = pWrong.Open(ctxFor(t, 10*time.Second), srv.locator())
	wqs := wrongAsker.questions()
	if len(wqs) != 2 || !wqs[1].Retry {
		t.Errorf("second HTTP proxy_password question = %+v, want Retry=true after 407 rejection", wqs)
	}

	// 407 with empty username: fails naming proxy and 407, asks no password.
	pNoUser := newTestPool(t, t.TempDir(), wrongAsker)
	mustSetRoute(t, pNoUser, srv.locator(), record(authProxy.json("")))
	_, err = pNoUser.Open(ctxFor(t, 10*time.Second), srv.locator())
	e = asError(t, err)
	if e.Code != "password_refused" || !strings.Contains(e.Sentence, authProxy.hostPort()) || !strings.Contains(e.Sentence, "407") {
		t.Fatalf("HTTP 407 no username = %+v, want password_refused naming proxy and 407", *e)
	}
	if got := wrongAsker.count("proxy_password"); got != 2 {
		t.Errorf("empty username asked proxy_password (total %d, want still 2)", got)
	}

	// Canceling the HTTP proxy password question fails with declined/canceled.
	pCancel := newTestPool(t, t.TempDir(), &asker{fn: func(q Question) (string, bool) { return answerCancel, false }})
	mustSetRoute(t, pCancel, srv.locator(), record(authProxy.json("alice")))
	_, err = pCancel.Open(ctxFor(t, 10*time.Second), srv.locator())
	if e := asError(t, err); e.Code != "declined" || !strings.Contains(e.Sentence, "canceled") {
		t.Fatalf("HTTP 407 cancel = %+v, want declined/canceled", *e)
	}

	// 403 Forbidden: error names proxy and 403; no password asked.
	for _, tc := range []struct {
		name       string
		statusLine string
		wantStatus string
	}{
		{"403", "HTTP/1.1 403 Forbidden", "403"},
		{"405", "HTTP/1.1 405 Method Not Allowed", "405"},
		{"502", "HTTP/1.1 502 Bad Gateway", "502"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			refuse := newFakeHTTPProxy(t)
			refuse.set(func(f *fakeHTTPProxy) { f.statusLine = tc.statusLine })
			aRef := trusting()
			pRef := newTestPool(t, t.TempDir(), aRef)
			mustSetRoute(t, pRef, srv.locator(), record(refuse.json("alice")))
			_, err := pRef.Open(ctxFor(t, 10*time.Second), srv.locator())
			e := asError(t, err)
			if e.Code != "unreachable" || !strings.Contains(e.Sentence, refuse.hostPort()) || !strings.Contains(e.Sentence, tc.wantStatus) {
				t.Fatalf("%s error = %+v, want unreachable naming proxy %s and status %s", tc.name, *e, refuse.hostPort(), tc.wantStatus)
			}
			if got := aRef.count("proxy_password"); got != 0 {
				t.Errorf("%s asked proxy_password %d times, want 0", tc.name, got)
			}
		})
	}

	// Non-CONNECT / non-HTTP responses are errors naming the proxy.
	for _, tc := range []struct {
		name string
		raw  []byte
	}{
		{"ssh banner", []byte("SSH-2.0-OpenSSH_9.6\r\n")},
		{"plain garbage", []byte("HELLO WORLD\r\n")},
		{"truncated 200", []byte("HTTP/1.1 200 OK\r\n")},
		{"bad header line", []byte("HTTP/1.1 200 OK\r\nnot-a-header\r\n\r\n")},
	} {
		t.Run("non-connect/"+tc.name, func(t *testing.T) {
			bad := newFakeHTTPProxy(t)
			bad.set(func(f *fakeHTTPProxy) { f.rawReply = tc.raw })
			pBad := newTestPool(t, t.TempDir(), trusting())
			mustSetRoute(t, pBad, srv.locator(), record(bad.json("")))
			_, err := pBad.Open(ctxFor(t, 10*time.Second), srv.locator())
			e := asError(t, err)
			if e.Code != "unreachable" || !strings.Contains(e.Sentence, bad.hostPort()) {
				t.Fatalf("non-connect %s = %+v, want unreachable naming proxy %s", tc.name, *e, bad.hostPort())
			}
		})
	}
}

func TestUnreachableProxyNamesProxyWithoutAskingPassword(t *testing.T) {
	srv := newTestServer(t)
	srv.install("rex")
	deadPort := closedTCPPort(t)
	deadHP := net.JoinHostPort("127.0.0.1", strconv.Itoa(deadPort))
	for _, scheme := range []string{"socks5", "http"} {
		t.Run(scheme, func(t *testing.T) {
			a := trusting()
			p := newTestPool(t, t.TempDir(), a)
			proxyJS := `{"scheme":"` + scheme + `","host":"127.0.0.1","port":` + strconv.Itoa(deadPort) + `,"username":"corp"}`
			mustSetRoute(t, p, srv.locator(), record(proxyJS))
			_, err := p.Open(ctxFor(t, 10*time.Second), srv.locator())
			e := asError(t, err)
			if e.Code != "unreachable" || !strings.Contains(e.Sentence, deadHP) {
				t.Fatalf("unreachable %s = %+v, want unreachable naming %s", scheme, *e, deadHP)
			}
			if got := a.count("proxy_password"); got != 0 {
				t.Errorf("unreachable proxy asked proxy_password %d times, want 0", got)
			}
			if srv.Logins() != 0 {
				t.Errorf("target received %d logins, want 0", srv.Logins())
			}
		})
	}
}

func TestProxyAndJumpHostComposeWithProxyOnFirstHopOnly(t *testing.T) {
	t.Run("socks5 auth + jump host", func(t *testing.T) {
		c := newChain(t)
		c.inner.set(func(s *testServer) { s.forwardsTo = []string{hostPort(c.target)} })
		proxy := newFakeSOCKS5(t)
		proxy.set(func(f *fakeSOCKS5) {
			f.requireAuth = true
			f.user = "corp"
			f.pass = "combo-secret"
		})
		a := &asker{fn: func(q Question) (string, bool) {
			switch q.Kind {
			case "hostkey":
				return "trust", true
			case "proxy_password":
				return "combo-secret", true
			}
			return "", false
		}}
		p := newTestPool(t, t.TempDir(), a)
		mustSetRoute(t, p, c.target.locator(), record(proxy.json("socks5", "corp"), hop(c.inner)))

		roundTrip(t, mustOpen(t, p, c.target.locator()), c.target, "through socks5 and jump host")

		// Proxy carried ONLY the first hop (inner), never the target directly.
		_, _, _, auth, targets := proxy.stats()
		if !equalStrings(auth, []string{"corp:combo-secret"}) {
			t.Errorf("proxy auth = %q, want [corp:combo-secret]", auth)
		}
		if len(targets) != 1 || targets[0].addr != hostPort(c.inner) {
			t.Errorf("proxy targets = %+v, want only the jump host %s", targets, hostPort(c.inner))
		}
		if got, want := c.inner.TcpForwards(), []string{hostPort(c.target)}; !equalStrings(got, want) {
			t.Errorf("jump host forwarded to %q, want %q", got, want)
		}
		if got := a.count("proxy_password"); got != 1 {
			t.Errorf("proxy_password questions = %d, want 1", got)
		}
		// Forgetting the target tears down the jump host and its proxied socket cleanly.
		p.Forget(c.target.locator())
		waitFor(t, 5*time.Second, "the target and jump host to close", func() bool {
			return c.target.Closed() == 1 && c.inner.Closed() == 1
		})
		waitFor(t, 5*time.Second, "the proxy sockets to close", func() bool {
			accepted, closed, _, _, _ := proxy.stats()
			return accepted == 2 && closed == 2
		})
		noPoolGoroutineLeft(t)
	})

	t.Run("http connect + jump host", func(t *testing.T) {
		c := newChain(t)
		c.inner.set(func(s *testServer) { s.forwardsTo = []string{hostPort(c.target)} })
		proxy := newFakeHTTPProxy(t)
		p := newTestPool(t, t.TempDir(), trusting())
		mustSetRoute(t, p, c.target.locator(), record(proxy.json(""), hop(c.inner)))

		roundTrip(t, mustOpen(t, p, c.target.locator()), c.target, "through http proxy and jump host")

		_, _, reqs := proxy.stats()
		if len(reqs) != 1 || reqs[0].target != hostPort(c.inner) {
			t.Errorf("HTTP proxy requests = %+v, want one CONNECT to jump host %s", reqs, hostPort(c.inner))
		}
		if got, want := c.inner.TcpForwards(), []string{hostPort(c.target)}; !equalStrings(got, want) {
			t.Errorf("jump host forwarded to %q, want %q", got, want)
		}
	})
}

func TestNoProxyLeavesDirectDialPathUnchanged(t *testing.T) {
	srv := newTestServer(t)
	srv.install("rex")
	var mu sync.Mutex
	var dialed []string
	p := NewPool(t.TempDir(), func(ctx context.Context, network, addr string) (net.Conn, error) {
		mu.Lock()
		dialed = append(dialed, network+" "+addr)
		mu.Unlock()
		var d net.Dialer
		return d.DialContext(ctx, network, addr)
	}, trusting())
	t.Cleanup(p.CloseAll)

	for _, js := range []string{"", "{}", `{"jumps":[],"proxy":null}`} {
		mustSetRoute(t, p, srv.locator(), js)
		mu.Lock()
		dialed = nil
		mu.Unlock()
		roundTrip(t, mustOpen(t, p, srv.locator()), srv, "direct without proxy")
		mu.Lock()
		got := append([]string(nil), dialed...)
		mu.Unlock()
		if want := []string{"tcp " + hostPort(srv)}; !equalStrings(got, want) {
			t.Errorf("route %s: dialed = %q, want %q", js, got, want)
		}
		p.Forget(srv.locator())
	}

	// Clearing a malformed proxy restores the direct dial path.
	mustSetRoute(t, p, srv.locator(), `{"proxy":{"scheme":"https","host":"proxy.example","port":443}}`)
	if _, err := p.Open(ctxFor(t, 5*time.Second), srv.locator()); asError(t, err).Code != "malformed" {
		t.Fatalf("malformed proxy error = %v, want malformed", err)
	}
	mustSetRoute(t, p, srv.locator(), "")
	mu.Lock()
	dialed = nil
	mu.Unlock()
	roundTrip(t, mustOpen(t, p, srv.locator()), srv, "after clearing malformed proxy")
	mu.Lock()
	got := append([]string(nil), dialed...)
	mu.Unlock()
	if want := []string{"tcp " + hostPort(srv)}; !equalStrings(got, want) {
		t.Errorf("after clear: dialed = %q, want %q", got, want)
	}
}

func TestMalformedProxyInStoredRouteFailsLoginWithMalformed(t *testing.T) {
	c := newChain(t)
	cases := []struct {
		name  string
		route string
	}{
		{"https scheme", `{"proxy":{"scheme":"https","host":"proxy.example","port":443}}`},
		{"socks4 scheme", `{"proxy":{"scheme":"socks4","host":"proxy.example","port":1080}}`},
		{"empty host", `{"proxy":{"scheme":"socks5","host":"","port":1080}}`},
		{"dash host", `{"proxy":{"scheme":"socks5","host":"-proxy","port":1080}}`},
		{"bad ipv6", `{"proxy":{"scheme":"socks5","host":":::","port":1080}}`},
		{"zero port", `{"proxy":{"scheme":"socks5","host":"proxy.example","port":0}}`},
		{"port over 65535", `{"proxy":{"scheme":"http","host":"proxy.example","port":70000}}`},
		{"dash username", `{"proxy":{"scheme":"socks5","host":"proxy.example","port":1080,"username":"-alice"}}`},
		{"colon username", `{"proxy":{"scheme":"http","host":"proxy.example","port":3128,"username":"a:b"}}`},
		{"password in json", `{"proxy":{"scheme":"socks5","host":"proxy.example","port":1080,"username":"a","password":"secret"}}`},
		{"password in url", `{"proxy":"socks5://user:secret@proxy.example:1080"}`},
		{"https url", `{"proxy":"https://proxy.example:443"}`},
		{"bad proxy type", `{"proxy":123}`},
		{"malformed proxy with jump host", `{"jumps":["` + hop(c.inner) + `"],"proxy":{"scheme":"https","host":"proxy.example","port":443}}`},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			p := newTestPool(t, t.TempDir(), trusting())
			mustSetRoute(t, p, c.target.locator(), tc.route)
			_, err := p.Open(ctxFor(t, 5*time.Second), c.target.locator())
			e := asError(t, err)
			if e.Code != "malformed" {
				t.Fatalf("%s: error = %+v, want malformed", tc.name, *e)
			}
			if c.target.Logins() != 0 || c.inner.Logins() != 0 {
				t.Errorf("%s: dialed target (%d) or jump (%d), want 0", tc.name, c.target.Logins(), c.inner.Logins())
			}
		})
	}

	// ParseProxy accepts socks5://, socks5h://, and http:// and rejects everything else.
	for raw, want := range map[string]Proxy{
		"socks5://Proxy.Example:1080":       {Scheme: "socks5", Host: "proxy.example", Port: 1080},
		"socks5h://alice@[2001:DB8::1]:1080": {Scheme: "socks5h", Host: "2001:db8::1", Port: 1080, Username: "alice"},
		"HTTP://proxy.example:3128":         {Scheme: "http", Host: "proxy.example", Port: 3128},
	} {
		got, err := ParseProxy(raw)
		if err != nil || got != want {
			t.Errorf("ParseProxy(%q) = %+v (%v), want %+v", raw, got, err, want)
		}
	}
	for _, bad := range []string{
		"", "https://proxy:443", "socks4://proxy:1080", "socks5://proxy", "socks5://u:p@proxy:1080",
		"http://proxy:8080/path", "http://proxy:8080?q=1", "http://-proxy:8080",
	} {
		if _, err := ParseProxy(bad); err == nil {
			t.Errorf("ParseProxy(%q) succeeded, want error", bad)
		} else if e := asError(t, err); e.Code != "malformed" {
			t.Errorf("ParseProxy(%q) code = %q, want malformed", bad, e.Code)
		}
	}
}

func TestProxyTimeoutAndCancellationCloseSocket(t *testing.T) {
	t.Run("socks5 silent proxy times out within step timeout", func(t *testing.T) {
		for _, stage := range []string{"greeting", "auth", "connect"} {
			t.Run(stage, func(t *testing.T) {
				srv := newTestServer(t)
				srv.install("rex")
				proxy := newFakeSOCKS5(t)
				proxy.set(func(f *fakeSOCKS5) {
					f.hangAt = stage
					if stage != "greeting" {
						f.requireAuth = true
						f.user = "corp"
						f.pass = "pw"
					}
				})
				a := &asker{fn: func(q Question) (string, bool) { return "pw", q.Kind == "proxy_password" }}
				p := newTestPool(t, t.TempDir(), a)
				p.connectTimeout = 250 * time.Millisecond
				mustSetRoute(t, p, srv.locator(), record(proxy.json("socks5", "corp")))

				begin := time.Now()
				_, err := p.Open(ctxFor(t, 5*time.Second), srv.locator())
				e := asError(t, err)
				if e.Code != "unreachable" || !strings.Contains(e.Sentence, proxy.hostPort()) {
					t.Fatalf("silent socks5 (%s) = %+v, want unreachable naming %s", stage, *e, proxy.hostPort())
				}
				if took := time.Since(begin); took > 2*time.Second {
					t.Errorf("silent socks5 (%s) took %v, want ~250ms", stage, took)
				}
				wantConns := 1
				if stage != "greeting" {
					wantConns = 2 // probe closes before prompt, second connection hangs at auth/connect
				}
				waitFor(t, 5*time.Second, "the hanging socks5 sockets to close", func() bool {
					accepted, closed, _, _, _ := proxy.stats()
					return accepted == wantConns && closed == wantConns
				})
			})
		}
	})

	t.Run("http silent proxy times out within step timeout", func(t *testing.T) {
		srv := newTestServer(t)
		srv.install("rex")
		proxy := newFakeHTTPProxy(t)
		proxy.set(func(f *fakeHTTPProxy) { f.hang = true })
		p := newTestPool(t, t.TempDir(), trusting())
		p.connectTimeout = 250 * time.Millisecond
		mustSetRoute(t, p, srv.locator(), record(proxy.json("")))

		begin := time.Now()
		_, err := p.Open(ctxFor(t, 2*time.Second), srv.locator())
		e := asError(t, err)
		if e.Code != "unreachable" || !strings.Contains(e.Sentence, proxy.hostPort()) {
			t.Fatalf("silent http = %+v, want unreachable naming %s", *e, proxy.hostPort())
		}
		if took := time.Since(begin); took > 1500*time.Millisecond {
			t.Errorf("silent http took %v, want ~250ms", took)
		}
		waitFor(t, 5*time.Second, "the hanging http socket to close", func() bool {
			accepted, closed, _ := proxy.stats()
			return accepted == 1 && closed == 1
		})
	})

	t.Run("cancellation closes hanging proxy socket", func(t *testing.T) {
		srv := newTestServer(t)
		srv.install("rex")
		proxy := newFakeHTTPProxy(t)
		proxy.set(func(f *fakeHTTPProxy) { f.hang = true })
		p := newTestPool(t, t.TempDir(), trusting())
		p.connectTimeout = 30 * time.Second
		mustSetRoute(t, p, srv.locator(), record(proxy.json("")))

		errc := make(chan error, 1)
		go func() {
			_, err := p.Open(context.Background(), srv.locator())
			errc <- err
		}()
		waitFor(t, 5*time.Second, "the proxy to accept", func() bool {
			accepted, _, _ := proxy.stats()
			return accepted == 1
		})
		p.Forget(srv.locator())
		select {
		case err := <-errc:
			if e := asError(t, err); e.Code != "closed_before_login" {
				t.Errorf("Open after Forget = %+v, want closed_before_login", *e)
			}
		case <-time.After(5 * time.Second):
			t.Fatal("Open did not return after Forget")
		}
		waitFor(t, 5*time.Second, "the canceled proxy socket to close", func() bool {
			_, closed, _ := proxy.stats()
			return closed == 1
		})
		noPoolGoroutineLeft(t)
	})

	t.Run("cancellation withdraws waiting proxy password question and closes socket", func(t *testing.T) {
		srv := newTestServer(t)
		srv.install("rex")
		proxy := newFakeSOCKS5(t)
		proxy.set(func(f *fakeSOCKS5) { f.requireAuth = true; f.user = "corp"; f.pass = "pw" })
		asked, gone := make(chan Question, 1), make(chan struct{})
		a := &ctxAsker{fn: func(ctx context.Context, q Question) (string, bool) {
			if q.Kind == "proxy_password" {
				asked <- q
				<-ctx.Done()
				close(gone)
				return "", false
			}
			return "trust", q.Kind == "hostkey"
		}}
		p := newTestPool(t, t.TempDir(), a)
		mustSetRoute(t, p, srv.locator(), record(proxy.json("socks5", "corp")))

		errc := make(chan error, 1)
		go func() {
			_, err := p.Open(context.Background(), srv.locator())
			errc <- err
		}()
		select {
		case <-asked:
		case <-time.After(5 * time.Second):
			t.Fatal("proxy_password question was not asked")
		}
		p.Forget(srv.locator())
		select {
		case <-gone:
		case <-time.After(5 * time.Second):
			t.Fatal("proxy_password question did not cancel")
		}
		select {
		case err := <-errc:
			if e := asError(t, err); e.Code != "closed_before_login" {
				t.Errorf("Open after Forget = %+v, want closed_before_login", *e)
			}
		case <-time.After(5 * time.Second):
			t.Fatal("Open did not return after Forget")
		}
		waitFor(t, 5*time.Second, "the proxy socket to close", func() bool {
			_, closed, _, _, _ := proxy.stats()
			return closed == 1
		})
		noPoolGoroutineLeft(t)
	})

	t.Run("slow proxy password answer does not consume connectTimeout", func(t *testing.T) {
		srv := newTestServer(t)
		srv.install("rex")
		srv.set(func(s *testServer) { s.bannerDelay = 350 * time.Millisecond })
		proxy := newFakeSOCKS5(t)
		proxy.set(func(f *fakeSOCKS5) { f.requireAuth = true; f.user = "corp"; f.pass = "pw" })
		a := &asker{fn: func(q Question) (string, bool) {
			if q.Kind == "proxy_password" {
				time.Sleep(650 * time.Millisecond) // longer than connectTimeout
				return "pw", true
			}
			return "trust", q.Kind == "hostkey"
		}}
		p := newTestPool(t, t.TempDir(), a)
		p.connectTimeout, p.handshakeFloor = 600*time.Millisecond, 150*time.Millisecond
		mustSetRoute(t, p, srv.locator(), record(proxy.json("socks5", "corp")))
		roundTrip(t, mustOpen(t, p, srv.locator()), srv, "after slow proxy password")
	})
}

func TestHTTPConnectPreservesTargetBytesBufferedAfter200(t *testing.T) {
	// A proxy that flushes the 200 response and initial target bytes in one TCP write must not lose them.
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { ln.Close() })
	go func() {
		c, err := ln.Accept()
		if err != nil {
			return
		}
		defer c.Close()
		br := bufio.NewReader(c)
		for {
			line, err := br.ReadString('\n')
			if err != nil || strings.TrimRight(line, "\r\n") == "" {
				break
			}
		}
		_, _ = io.WriteString(c, "HTTP/1.1 200 Connection Established\r\n\r\nSSH-2.0-Buffered\r\n")
		_, _ = io.Copy(io.Discard, c)
	}()
	port := ln.Addr().(*net.TCPAddr).Port
	proxy := Proxy{Scheme: "http", Host: "127.0.0.1", Port: port}
	var d net.Dialer
	dial := proxyDial(d.DialContext, proxy, Target{User: "rex", Host: "example.invalid", Port: 22}, nil, 5*time.Second)
	conn, err := dial(context.Background(), "tcp", "example.invalid:22")
	if err != nil {
		t.Fatalf("proxyDial: %v", err)
	}
	defer conn.Close()
	buf := make([]byte, len("SSH-2.0-Buffered\r\n"))
	if _, err := io.ReadFull(conn, buf); err != nil {
		t.Fatalf("ReadFull: %v", err)
	}
	if string(buf) != "SSH-2.0-Buffered\r\n" {
		t.Errorf("got %q, want %q", buf, "SSH-2.0-Buffered\r\n")
	}
}

// P2-1: when proxy auth succeeds and a subsequent retryable failure occurs (SOCKS5 REP 0x05 or HTTP 502),
// redials answer from memory without asking the user again; Forget or a new pool asks again.
func TestProxyPasswordReusedInMemoryAcrossRetryableFailuresAndClearedOnForget(t *testing.T) {
	t.Run("socks5 auth then REP 0x05 redials", func(t *testing.T) {
		srv := newTestServer(t)
		srv.install("rex")
		proxy := newFakeSOCKS5(t)
		proxy.set(func(f *fakeSOCKS5) {
			f.requireAuth = true
			f.user = "corp"
			f.pass = "retry-secret"
			f.replyCode = 0x05 // connection refused on target
		})
		a := &asker{fn: func(q Question) (string, bool) {
			if q.Kind == "proxy_password" {
				return "retry-secret", true
			}
			return "trust", q.Kind == "hostkey"
		}}
		p := newTestPool(t, t.TempDir(), a)
		mustSetRoute(t, p, srv.locator(), record(proxy.json("socks5", "corp")))

		// First two dials fail with retryable unreachable after proxy auth succeeded.
		for range 2 {
			_, err := p.Open(ctxFor(t, 10*time.Second), srv.locator())
			if e := asError(t, err); e.Code != "unreachable" {
				t.Fatalf("retryable socks5 = %+v, want unreachable", *e)
			}
		}
		if got := a.count("proxy_password"); got != 1 {
			t.Fatalf("proxy_password questions across retries = %d, want 1", got)
		}
		// Forgetting mid-retry (before connecting) clears the in-memory password so the next attempt asks again.
		p.Forget(srv.locator())
		proxy.set(func(f *fakeSOCKS5) { f.replyCode = 0 })
		roundTrip(t, mustOpen(t, p, srv.locator()), srv, "after mid-retry forget")
		if got := a.count("proxy_password"); got != 2 {
			t.Fatalf("proxy_password questions after mid-retry Forget = %d, want 2", got)
		}
		// Once connected, Pool.login releases the in-memory proxy password WITHOUT Forget (P3-5):
		// closing the server connection forces a fresh login that must ask again.
		srv.closeConns()
		waitFor(t, 5*time.Second, "the target connection to end", func() bool { return !p.connected(srv.locator()) })
		roundTrip(t, mustOpen(t, p, srv.locator()), srv, "after server disconnect without forget")
		if got := a.count("proxy_password"); got != 3 {
			t.Errorf("proxy_password questions after login-success release = %d, want 3", got)
		}
	})

	t.Run("http 407 auth then 502 redials", func(t *testing.T) {
		srv := newTestServer(t)
		srv.install("rex")
		proxy := newFakeHTTPProxy(t)
		// Unreachable alias causes the fake HTTP proxy to return 502 after verifying Basic auth.
		deadTarget := "ssh://rex@target.invalid:2222"
		deadAddr := net.JoinHostPort("127.0.0.1", strconv.Itoa(closedTCPPort(t)))
		proxy.set(func(f *fakeHTTPProxy) {
			f.requireAuth = true
			f.user = "alice"
			f.pass = "http-retry-secret"
			f.alias["target.invalid:2222"] = deadAddr
		})
		a := &asker{fn: func(q Question) (string, bool) {
			if q.Kind == "proxy_password" {
				return "http-retry-secret", true
			}
			return "trust", q.Kind == "hostkey"
		}}
		p := newTestPool(t, t.TempDir(), a)
		mustSetRoute(t, p, deadTarget, record(proxy.json("alice")))

		for range 2 {
			_, err := p.Open(ctxFor(t, 10*time.Second), deadTarget)
			if e := asError(t, err); e.Code != "unreachable" || !strings.Contains(e.Sentence, "502") {
				t.Fatalf("retryable http = %+v, want unreachable 502", *e)
			}
		}
		proxy.set(func(f *fakeHTTPProxy) { f.alias["target.invalid:2222"] = hostPort(srv) })
		roundTrip(t, mustOpen(t, p, deadTarget), srv, "after http 502 retries")
		if got := a.count("proxy_password"); got != 1 {
			t.Fatalf("proxy_password questions across HTTP 502 retries = %d, want 1", got)
		}
		// Forget (new login) asks again.
		p.Forget(deadTarget)
		roundTrip(t, mustOpen(t, p, deadTarget), srv, "after http forget")
		if got := a.count("proxy_password"); got != 2 {
			t.Errorf("proxy_password questions after Forget = %d, want 2", got)
		}
	})
}

// P2-2: SOCKS5 closes its negotiation probe before asking the user and opens a fresh TCP connection
// after the answer, so a proxy with a short negotiation timeout (like Dante's timeout.negotiate) succeeds.
func TestSOCKS5ReconnectsFreshAfterUserTypesSlowly(t *testing.T) {
	srv := newTestServer(t)
	srv.install("rex")
	proxy := newFakeSOCKS5(t)
	proxy.set(func(f *fakeSOCKS5) {
		f.requireAuth = true
		f.user = "corp"
		f.pass = "slow-secret"
		f.negotiateTimeout = 80 * time.Millisecond
	})
	a := &asker{fn: func(q Question) (string, bool) {
		if q.Kind == "proxy_password" {
			time.Sleep(220 * time.Millisecond) // longer than proxy's negotiateTimeout
			return "slow-secret", true
		}
		return "trust", q.Kind == "hostkey"
	}}
	p := newTestPool(t, t.TempDir(), a)
	mustSetRoute(t, p, srv.locator(), record(proxy.json("socks5", "corp")))

	roundTrip(t, mustOpen(t, p, srv.locator()), srv, "after slow answer on strict proxy")
	accepted, _, _, auth, _ := proxy.stats()
	if accepted != 2 {
		t.Errorf("accepted connections = %d, want 2 (closed probe + fresh auth)", accepted)
	}
	if !equalStrings(auth, []string{"corp:slow-secret"}) {
		t.Errorf("auth sent = %q, want [corp:slow-secret]", auth)
	}
	if got := a.count("proxy_password"); got != 1 {
		t.Errorf("proxy_password questions = %d, want 1", got)
	}
}

// P3-1: a SOCKS5 password over 255 bytes fails with its own sentence ("longer than SOCKS5 allows")
// without sending credentials to the proxy or blaming the proxy for rejecting them.
func TestSOCKS5PasswordLongerThan255BytesExplainsLimit(t *testing.T) {
	srv := newTestServer(t)
	srv.install("rex")
	proxy := newFakeSOCKS5(t)
	proxy.set(func(f *fakeSOCKS5) { f.requireAuth = true; f.user = "corp"; f.pass = "pw" })
	longPass := strings.Repeat("x", 256)
	a := &asker{fn: func(q Question) (string, bool) { return longPass, q.Kind == "proxy_password" }}
	p := newTestPool(t, t.TempDir(), a)
	mustSetRoute(t, p, srv.locator(), record(proxy.json("socks5", "corp")))

	_, err := p.Open(ctxFor(t, 10*time.Second), srv.locator())
	e := asError(t, err)
	if e.Code != "password_refused" {
		t.Fatalf("long password error = %+v, want password_refused", *e)
	}
	if !strings.Contains(e.Sentence, proxy.hostPort()) || !strings.Contains(e.Sentence, "longer than SOCKS5 allows") {
		t.Errorf("sentence %q should name proxy %s and say longer than SOCKS5 allows", e.Sentence, proxy.hostPort())
	}
	if strings.Contains(e.Sentence, "rejected") || strings.Contains(e.Sentence, longPass) {
		t.Errorf("sentence %q must not blame proxy rejection or leak password", e.Sentence)
	}
	_, _, _, auth, _ := proxy.stats()
	if len(auth) != 0 {
		t.Errorf("auth sent = %q, want none (rejected locally before RFC 1929 write)", auth)
	}
	// P3-4: the local length rejection must not set Retry=true on the next prompt (the proxy never rejected anything).
	_, _ = p.Open(ctxFor(t, 10*time.Second), srv.locator())
	lqs := a.questions()
	if len(lqs) != 2 || lqs[1].Retry {
		t.Errorf("second prompt after >255-byte error = %+v, want Retry=false", lqs)
	}
}

// P2-1 & P3-2 (round 3): each remote asks its own proxy_password question (no Go-side cross-remote coalescing),
// so disconnecting or removing T1 before answering never declines T2; and once T1's proxy password is accepted in Go's
// memory cache, a second chain T2 reaching the same proxy answers from memory without asking the user.
func TestTwoChainsSharingProxySurvivePeerForgetAndReuseAcceptedPassword(t *testing.T) {
	t.Run("forgetting T1 while waiting does not decline T2", func(t *testing.T) {
		for _, mode := range []string{"disconnect", "remove"} {
			t.Run(mode, func(t *testing.T) {
				hopSrv := newTestServer(t)
				t1 := newTestServer(t)
				t2 := newTestServer(t)
				for _, s := range []*testServer{hopSrv, t1, t2} {
					s.install("rex")
				}
				proxy := newFakeSOCKS5(t)
				proxy.set(func(f *fakeSOCKS5) { f.requireAuth = true; f.user = "corp"; f.pass = "shared-secret" })

				q := NewQueue()
				p := newTestPool(t, t.TempDir(), q)
				routeJS := record(proxy.json("socks5", "corp"), hop(hopSrv))
				mustSetRoute(t, p, t1.locator(), routeJS)
				mustSetRoute(t, p, t2.locator(), routeJS)

				res1 := make(chan error, 1)
				res2 := make(chan struct {
					c   net.Conn
					err error
				}, 1)
				go func() {
					_, err := p.Open(ctxFor(t, 10*time.Second), t1.locator())
					res1 <- err
				}()
				go func() {
					c, err := p.Open(ctxFor(t, 10*time.Second), t2.locator())
					res2 <- struct {
						c   net.Conn
						err error
					}{c, err}
				}()

				// Both T1 and T2 post their own proxy_password questions.
				waitFor(t, 5*time.Second, "both remotes to ask proxy_password", func() bool {
					var got1, got2 bool
					for _, item := range q.Pending() {
						if item.Kind == "proxy_password" && item.Target == t1.locator() {
							got1 = true
						}
						if item.Kind == "proxy_password" && item.Target == t2.locator() {
							got2 = true
						}
					}
					return got1 && got2
				})

				// Simulate Kotlin disconnecting or removing T1 (declining T1's question, clearing route on remove, calling Forget).
				for _, item := range q.Pending() {
					if item.Kind == "proxy_password" && item.Target == t1.locator() {
						q.Answer(item.ID, "", false)
					}
				}
				if mode == "remove" {
					mustSetRoute(t, p, t1.locator(), "")
				}
				p.Forget(t1.locator())
				select {
				case <-res1:
				case <-time.After(5 * time.Second):
					t.Fatal("T1 did not finish after Forget")
				}

				// T2's own proxy_password question is still waiting: answer it and trust host keys -> T2 connects.
				var t2ID int64
				for _, item := range q.Pending() {
					if item.Kind == "proxy_password" && item.Target == t2.locator() {
						t2ID = item.ID
					}
				}
				if t2ID == 0 {
					t.Fatal("T2's proxy_password question disappeared when T1 was forgotten")
				}
				if !q.Answer(t2ID, "shared-secret", true) {
					t.Fatal("failed to answer T2's proxy_password question")
				}
				// Trust host keys as T2 connects through hopSrv -> t2.
				doneTrust := make(chan struct{})
				go func() {
					for {
						select {
						case <-doneTrust:
							return
						case <-time.After(10 * time.Millisecond):
							for _, item := range q.Pending() {
								if item.Kind == "hostkey" {
									q.Answer(item.ID, "trust", true)
								}
							}
						}
					}
				}()
				r2 := <-res2
				close(doneTrust)
				if r2.err != nil {
					t.Fatalf("T2 Open failed after T1 %s: %v", mode, r2.err)
				}
				t.Cleanup(func() { r2.c.Close() })
				roundTrip(t, r2.c, t2, "t2 survived t1 "+mode)
			})
		}
	})

	t.Run("second chain reuses accepted proxy password from Go cache without asking", func(t *testing.T) {
		hopSrv := newTestServer(t)
		t1 := newTestServer(t)
		t2 := newTestServer(t)
		for _, s := range []*testServer{hopSrv, t1, t2} {
			s.install("rex")
		}
		proxy := newFakeSOCKS5(t)
		proxy.set(func(f *fakeSOCKS5) {
			f.requireAuth = true
			f.user = "corp"
			f.pass = "shared-secret"
			f.replyCode = 0x05 // keep T1 unfinished after proxy auth succeeds
		})
		a := &asker{fn: func(q Question) (string, bool) {
			if q.Kind == "proxy_password" {
				return "shared-secret", true
			}
			return "trust", q.Kind == "hostkey"
		}}
		p := newTestPool(t, t.TempDir(), a)
		routeJS := record(proxy.json("socks5", "corp"), hop(hopSrv))
		mustSetRoute(t, p, t1.locator(), routeJS)
		mustSetRoute(t, p, t2.locator(), routeJS)

		// T1 authenticates to the proxy (cached in Go), then fails CONNECT with retryable REP 0x05.
		if _, err := p.Open(ctxFor(t, 10*time.Second), t1.locator()); asError(t, err).Code != "unreachable" {
			t.Fatalf("T1 retryable open = %v, want unreachable", err)
		}
		// Proxy target comes up; T2 dials through the same proxy and answers from Go's accepted-password cache.
		proxy.set(func(f *fakeSOCKS5) { f.replyCode = 0 })
		roundTrip(t, mustOpen(t, p, t2.locator()), t2, "t2 via accepted cache")
		if got := a.count("proxy_password"); got != 1 {
			t.Errorf("proxy_password questions across T1 and T2 = %d, want 1", got)
		}
	})

	t.Run("Forget or SetRoute racing with keepProxyPass does not re-attach stale holder", func(t *testing.T) {
		p := newTestPool(t, t.TempDir(), nil)
		proxy := Proxy{Scheme: "socks5", Host: "proxy.example", Port: 1080, Username: "corp"}
		tg := Target{User: "rex", Host: "lab.example", Port: 22}
		key := proxy.authKey()
		holder := tg.String()

		p.mu.Lock()
		epoch, gen := p.proxyEpoch, p.proxyGen[holder]
		p.mu.Unlock()
		// Concurrent Forget bumps holder's generation.
		p.Forget(holder)
		p.keepProxyPass(context.Background(), key, holder, []byte("stale-secret"), epoch, gen)
		p.mu.Lock()
		_, present := p.proxyPasses[key]
		p.mu.Unlock()
		if present {
			t.Fatal("stale keepProxyPass re-attached holder after Forget")
		}

		// Concurrent SetRoute also bumps holder's generation.
		p.mu.Lock()
		epoch, gen = p.proxyEpoch, p.proxyGen[holder]
		p.mu.Unlock()
		mustSetRoute(t, p, holder, "")
		p.keepProxyPass(context.Background(), key, holder, []byte("stale-secret"), epoch, gen)
		p.mu.Lock()
		_, present = p.proxyPasses[key]
		p.mu.Unlock()
		if present {
			t.Fatal("stale keepProxyPass re-attached holder after SetRoute")
		}
	})
}

// P3-7: SOCKS5 sends IPv6 targets with ATYP 0x04 and drains BND.ADDR replies of type 0x03 (domain) and 0x04 (IPv6).
func TestSOCKS5IPv6TargetAndDomainOrIPv6BindReplies(t *testing.T) {
	cases := []struct {
		name     string
		bndReply []byte
	}{
		{"domain BND.ADDR", append(append([]byte{0x03, byte(len("proxy.internal"))}, []byte("proxy.internal")...), 0x04, 0x38)},
		{"ipv6 BND.ADDR", append(append([]byte{0x04}, net.ParseIP("::1").To16()...), 0x04, 0x38)},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			srv := newTestServer(t)
			srv.install("rex")
			proxy := newFakeSOCKS5(t)
			const v6Target = "ssh://rex@[2001:db8::1]:2222"
			proxy.set(func(f *fakeSOCKS5) {
				f.alias["[2001:db8::1]:2222"] = hostPort(srv)
				f.bndReply = tc.bndReply
			})
			p := newTestPool(t, t.TempDir(), trusting())
			mustSetRoute(t, p, v6Target, record(proxy.json("socks5", "")))

			roundTrip(t, mustOpen(t, p, v6Target), srv, "ipv6 target "+tc.name)
			_, _, _, _, targets := proxy.stats()
			if len(targets) != 1 || targets[0].atyp != 0x04 || targets[0].addr != "[2001:db8::1]:2222" {
				t.Errorf("targets = %+v, want [{atyp:4 addr:[2001:db8::1]:2222}]", targets)
			}
		})
	}
}

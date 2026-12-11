package rexssh

import (
	"bufio"
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/netip"
	"net/url"
	"strconv"
	"strings"
	"time"
)

// Proxy is a SOCKS5 or HTTP CONNECT proxy that carries the first TCP connection of a route (#888):
// directly to the target, or to the first jump host when the route also has jump hosts.
// It never holds a password on disk: when the proxy authenticates, the dialer asks the pool's Asker
// once and holds an accepted password in memory only until the login connects, is forgotten, or fails auth.
type Proxy struct {
	Scheme   string // "socks5", "socks5h", or "http"
	Host     string // canonical lower-case host (IPv6 without brackets)
	Port     int    // 1..65535
	Username string // "" for none
}

// HostPort is the proxy's address in host:port form (with brackets around IPv6).
func (p Proxy) HostPort() string { return net.JoinHostPort(p.Host, strconv.Itoa(p.Port)) }

func (p Proxy) isSOCKS5() bool { return p.Scheme == "socks5" || p.Scheme == "socks5h" }

// proxyAuthKey identifies a proxy's authentication scope in memory.
type proxyAuthKey struct {
	scheme   string
	host     string
	port     int
	username string
}

func (p Proxy) authKey() proxyAuthKey {
	return proxyAuthKey{scheme: p.Scheme, host: p.Host, port: p.Port, username: p.Username}
}

// proxySecret holds a proxy password in memory while one or more unfinished logins need it
// (retrying after a retryable failure or joining a shared proxy). It is never written to disk
// and is zeroed with clear() once no holder remains or when the proxy rejects it.
type proxySecret struct {
	pass    []byte
	holders map[string]struct{}
}

// proxyAuthHooks supplies in-memory password caching, prompting, and accept/reject/drop callbacks
// for a proxy dial. Standalone proxyDial callers may leave it nil to fall back to askProxyPasswordDirect.
type proxyAuthHooks struct {
	cached func() ([]byte, bool)
	ask    func(ctx context.Context) (string, error)
	accept func(ctx context.Context, pass []byte)
	reject func()
	drop   func()
}

// proxyJSON is the object shape the app stores for a route's proxy (Kotlin's SshProxy).
type proxyJSON struct {
	Scheme   string  `json:"scheme"`
	Host     string  `json:"host"`
	Port     int     `json:"port"`
	Username string  `json:"username"`
	Password *string `json:"password"`
}

// ParseProxy parses a proxy URL: socks5://[user@]host:port, socks5h://[user@]host:port, or
// http://[user@]host:port. Both socks5:// and socks5h:// resolve the target on the proxy.
// Passwords in the URL, unsupported schemes (such as https:// or socks4://), missing ports,
// paths, queries and fragments are rejected with a malformed *Error.
func ParseProxy(raw string) (Proxy, error) {
	if raw == "" || strings.ContainsFunc(raw, isSpaceOrControl) {
		return Proxy{}, errMalformedProxy()
	}
	u, err := url.Parse(raw)
	if err != nil {
		return Proxy{}, errMalformedProxy()
	}
	if u.Opaque != "" || u.RawQuery != "" || u.ForceQuery || u.Fragment != "" || (u.Path != "" && u.Path != "/") {
		return Proxy{}, errMalformedProxy()
	}
	var username string
	if u.User != nil {
		if _, hasPass := u.User.Password(); hasPass {
			return Proxy{}, errProxyHasPassword()
		}
		username = u.User.Username()
	}
	portStr := u.Port()
	if portStr == "" {
		return Proxy{}, errMalformedProxy()
	}
	port, err := strconv.Atoi(portStr)
	if err != nil {
		return Proxy{}, errMalformedProxy()
	}
	return validateProxy(u.Scheme, u.Hostname(), port, username)
}

// parseProxyJSON reads the "proxy" field of a stored route record: null or absent means no proxy;
// an object matches Kotlin's SshProxy; a JSON string is read by ParseProxy. Any malformed proxy
// returns a *Error with code "malformed".
func parseProxyJSON(raw json.RawMessage) (*Proxy, *Error) {
	trimmed := bytes.TrimSpace(raw)
	if len(trimmed) == 0 || bytes.Equal(trimmed, []byte("null")) {
		return nil, nil
	}
	switch trimmed[0] {
	case '{':
		var pj proxyJSON
		if err := json.Unmarshal(trimmed, &pj); err != nil {
			return nil, errMalformedProxy()
		}
		if pj.Password != nil && *pj.Password != "" {
			return nil, errProxyHasPassword()
		}
		p, err := validateProxy(pj.Scheme, pj.Host, pj.Port, pj.Username)
		if err != nil {
			return nil, asMalformedProxy(err)
		}
		return &p, nil
	case '"':
		var s string
		if err := json.Unmarshal(trimmed, &s); err != nil {
			return nil, errMalformedProxy()
		}
		p, err := ParseProxy(s)
		if err != nil {
			return nil, asMalformedProxy(err)
		}
		return &p, nil
	default:
		return nil, errMalformedProxy()
	}
}

func asMalformedProxy(err error) *Error {
	var e *Error
	if errors.As(err, &e) {
		return e
	}
	return errMalformedProxy()
}

// validateProxy checks the scheme, host, port and optional username of a proxy.
// RFC 1929 limits SOCKS5 usernames to 255 bytes.
func validateProxy(scheme, host string, port int, username string) (Proxy, error) {
	s := strings.ToLower(scheme)
	if s != "socks5" && s != "socks5h" && s != "http" {
		return Proxy{}, errMalformedProxy()
	}
	if host == "" || strings.ContainsFunc(host, isSpaceOrControl) || strings.HasPrefix(host, "-") || !validHost(host) {
		return Proxy{}, errMalformedProxy()
	}
	if strings.Contains(host, ":") {
		if _, err := netip.ParseAddr(host); err != nil {
			return Proxy{}, errMalformedProxy()
		}
	}
	if port < 1 || port > 65535 {
		return Proxy{}, errMalformedProxy()
	}
	if username != "" {
		if strings.ContainsFunc(username, isSpaceOrControl) || strings.HasPrefix(username, "-") || !validUser(username) || len(username) > 255 {
			return Proxy{}, errMalformedProxy()
		}
	}
	return Proxy{Scheme: s, Host: strings.ToLower(host), Port: port, Username: username}, nil
}

// proxyPasswordText is the wording of the proxy_password question, matching passwordText's pattern.
func proxyPasswordText(p Proxy) string {
	return "Enter the proxy password for " + p.Username + " on " + p.HostPort() + "."
}

// proxyPass returns a copy of the in-memory proxy password for key if one is held and holder's
// generation is still current (no Forget, SetRoute, CloseAll or finished login intervened).
func (p *Pool) proxyPass(key proxyAuthKey, holder string, epoch, gen uint64) ([]byte, bool) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.proxyEpoch != epoch || p.proxyGen[holder] != gen {
		return nil, false
	}
	if s := p.proxyPasses[key]; s != nil {
		s.holders[holder] = struct{}{}
		return bytes.Clone(s.pass), true
	}
	return nil, false
}

// keepProxyPass stores an accepted proxy password in memory under holder until holder connects, is
// forgotten, changes route, or the proxy rejects it. If ctx ended or Forget/SetRoute/CloseAll bumped
// holder's generation meanwhile, the stale holder is not re-attached (#888).
func (p *Pool) keepProxyPass(ctx context.Context, key proxyAuthKey, holder string, pass []byte, epoch, gen uint64) {
	if ctx.Err() != nil {
		return
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.proxyEpoch != epoch || p.proxyGen[holder] != gen {
		return
	}
	if s := p.proxyPasses[key]; s != nil {
		clear(s.pass)
		s.pass = bytes.Clone(pass)
		s.holders[holder] = struct{}{}
		return
	}
	p.proxyPasses[key] = &proxySecret{
		pass:    bytes.Clone(pass),
		holders: map[string]struct{}{holder: {}},
	}
}

// dropProxyPass zeroes and removes key from the in-memory cache without marking holder for Retry
// (used when a password is rejected locally before reaching the proxy, such as >255 bytes in SOCKS5).
func (p *Pool) dropProxyPass(key proxyAuthKey) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if s := p.proxyPasses[key]; s != nil {
		clear(s.pass)
		delete(p.proxyPasses, key)
	}
}

// rejectProxyPass zeroes and removes key from the in-memory cache and marks holder for Retry if
// holder's generation is still current.
func (p *Pool) rejectProxyPass(key proxyAuthKey, holder string, epoch, gen uint64) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if s := p.proxyPasses[key]; s != nil {
		clear(s.pass)
		delete(p.proxyPasses, key)
	}
	if p.proxyEpoch == epoch && p.proxyGen[holder] == gen {
		p.proxyRetry[holder] = true
	}
}

// releaseProxyPass drops holder from every in-memory proxy password it held, zeroing and deleting
// entries that have no holders left, bumps holder's generation so in-flight dials cannot re-attach,
// and clears holder's proxy Retry mark.
func (p *Pool) releaseProxyPass(holder string) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.releaseProxyPassLocked(holder)
}

// releaseProxyPassLocked is releaseProxyPass with p.mu already held.
func (p *Pool) releaseProxyPassLocked(holder string) {
	p.proxyGen[holder]++
	delete(p.proxyRetry, holder)
	for k, s := range p.proxyPasses {
		delete(s.holders, holder)
		if len(s.holders) == 0 {
			clear(s.pass)
			delete(p.proxyPasses, k)
		}
	}
}

// askProxyPassword returns an accepted proxy password from memory if one is held, else asks the
// pool's Asker under target's own locator (no Go-side cross-remote prompt coalescing, so closing
// one remote never declines another; Kotlin's answerProxyPasswords groups same-text dialogs, #888).
func (p *Pool) askProxyPassword(ctx context.Context, target Target, proxy Proxy, epoch, gen uint64) (string, error) {
	if p.ask == nil {
		return "", errDeclined()
	}
	key := proxy.authKey()
	holder := target.String()
	p.mu.Lock()
	if p.proxyEpoch == epoch && p.proxyGen[holder] == gen {
		if s := p.proxyPasses[key]; s != nil {
			s.holders[holder] = struct{}{}
			pass := string(s.pass)
			p.mu.Unlock()
			return pass, nil
		}
	}
	retry := p.proxyRetry[holder]
	delete(p.proxyRetry, holder)
	p.mu.Unlock()
	answer, ok := p.ask.Ask(ctx, Question{
		Kind:   "proxy_password",
		Target: holder,
		Text:   proxyPasswordText(proxy),
		Retry:  retry,
	})
	if !ok {
		if ctx.Err() != nil {
			return "", ctx.Err()
		}
		if answer == answerCancel {
			return "", errCanceled(target)
		}
		return "", errDeclined()
	}
	return answer, nil
}

// proxyDialer returns a DialFunc that reaches its address through proxy over the pool's own dialer,
// using the pool's in-memory accepted-password cache and Asker when the proxy authenticates.
func (p *Pool) proxyDialer(proxy Proxy, target Target) DialFunc {
	key := proxy.authKey()
	holder := target.String()
	p.mu.Lock()
	epoch, gen := p.proxyEpoch, p.proxyGen[holder]
	p.mu.Unlock()
	hooks := &proxyAuthHooks{
		cached: func() ([]byte, bool) { return p.proxyPass(key, holder, epoch, gen) },
		ask:    func(ctx context.Context) (string, error) { return p.askProxyPassword(ctx, target, proxy, epoch, gen) },
		accept: func(ctx context.Context, pass []byte) { p.keepProxyPass(ctx, key, holder, pass, epoch, gen) },
		reject: func() { p.rejectProxyPass(key, holder, epoch, gen) },
		drop:   func() { p.dropProxyPass(key) },
	}
	return proxyDialWithHooks(p.dial, proxy, target, p.ask, p.connectTimeout, hooks)
}

// proxyDial wraps base in a DialFunc that tunnels TCP connections through proxy (SOCKS5 or HTTP CONNECT).
// The target address is sent to the proxy as its hostname and port, never pre-resolved locally.
func proxyDial(base DialFunc, proxy Proxy, target Target, ask Asker, stepTimeout time.Duration) DialFunc {
	return proxyDialWithHooks(base, proxy, target, ask, stepTimeout, nil)
}

func proxyDialWithHooks(base DialFunc, proxy Proxy, target Target, ask Asker, stepTimeout time.Duration, hooks *proxyAuthHooks) DialFunc {
	if hooks == nil {
		hooks = &proxyAuthHooks{
			cached: func() ([]byte, bool) { return nil, false },
			ask:    func(ctx context.Context) (string, error) { return askProxyPasswordDirect(ctx, ask, target, proxy) },
			accept: func(context.Context, []byte) {},
			reject: func() {},
			drop:   func() {},
		}
	}
	return func(ctx context.Context, network, addr string) (net.Conn, error) {
		if proxy.isSOCKS5() {
			return dialSOCKS5(ctx, base, proxy, addr, stepTimeout, hooks)
		}
		return dialHTTP(ctx, base, proxy, addr, stepTimeout, hooks)
	}
}

// askProxyPasswordDirect asks ask directly when proxyDial is called outside a Pool.
func askProxyPasswordDirect(ctx context.Context, ask Asker, target Target, proxy Proxy) (string, error) {
	if ask == nil {
		return "", errDeclined()
	}
	answer, ok := ask.Ask(ctx, Question{
		Kind:   "proxy_password",
		Target: target.String(),
		Text:   proxyPasswordText(proxy),
	})
	if !ok {
		if ctx.Err() != nil {
			return "", ctx.Err()
		}
		if answer == answerCancel {
			return "", errCanceled(target)
		}
		return "", errDeclined()
	}
	return answer, nil
}

// dialProxyTCP connects to proxy over base within stepTimeout.
func dialProxyTCP(ctx context.Context, base DialFunc, proxy Proxy, stepTimeout time.Duration) (net.Conn, error) {
	dctx, cancel := context.WithTimeout(ctx, stepTimeout)
	conn, err := base(dctx, "tcp", proxy.HostPort())
	cancel()
	if err != nil {
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		return nil, errProxyUnreachable(proxy)
	}
	return conn, nil
}

func proxyIOErr(ctx context.Context, proxy Proxy, proto string, err error) error {
	if ctx.Err() != nil {
		return ctx.Err()
	}
	var ne net.Error
	if errors.As(err, &ne) && ne.Timeout() {
		return errProxyTimeout(proxy)
	}
	return errProxyProtocol(proxy, proto)
}

// splitTargetAddr validates host:port without resolving host locally.
func splitTargetAddr(addr string) (host string, port int, err error) {
	if strings.ContainsAny(addr, "\r\n") {
		return "", 0, errMalformed()
	}
	h, p, err := net.SplitHostPort(addr)
	if err != nil || h == "" {
		return "", 0, errMalformed()
	}
	n, err := strconv.Atoi(p)
	if err != nil || n < 1 || n > 65535 {
		return "", 0, errMalformed()
	}
	return h, n, nil
}

// dialSOCKS5 connects to addr through a SOCKS5 proxy (RFC 1928) with optional username/password
// sub-negotiation (RFC 1929). Both socks5:// and socks5h:// send hostnames as ATYP DOMAINNAME so
// the proxy resolves the target; no local DNS lookup is performed. When authentication is required
// and no password is held in memory yet, the probe connection closes before asking the user and a
// fresh TCP connection redoes the greeting and RFC 1929 auth after the answer arrives.
func dialSOCKS5(ctx context.Context, base DialFunc, proxy Proxy, addr string, stepTimeout time.Duration, hooks *proxyAuthHooks) (net.Conn, error) {
	host, port, err := splitTargetAddr(addr)
	if err != nil {
		return nil, err
	}
	var atyp byte
	var addrPayload []byte
	if ip, err := netip.ParseAddr(host); err == nil {
		ip = ip.Unmap()
		if ip.Is4() {
			atyp = 0x01
			a4 := ip.As4()
			addrPayload = a4[:]
		} else {
			atyp = 0x04
			a16 := ip.As16()
			addrPayload = a16[:]
		}
	} else {
		if len(host) > 255 {
			return nil, errMalformed()
		}
		atyp = 0x03
		addrPayload = make([]byte, 1+len(host))
		addrPayload[0] = byte(len(host))
		copy(addrPayload[1:], host)
	}

	var cachedPass []byte
	var hasCached bool
	if proxy.Username != "" {
		cachedPass, hasCached = hooks.cached()
		defer clear(cachedPass)
	}

	conn, needAuth, err := socks5ConnectOnce(ctx, base, proxy, addr, atyp, addrPayload, port, cachedPass, hasCached, stepTimeout, hooks)
	if err != nil {
		return nil, err
	}
	if conn != nil {
		return conn, nil
	}
	if !needAuth {
		return nil, errProxyProtocol(proxy, "SOCKS5")
	}

	// Probe connection is closed; ask the user with no idle proxy socket open.
	pass, err := hooks.ask(ctx)
	if err != nil {
		return nil, err
	}
	if len(pass) > 255 {
		hooks.drop()
		return nil, errProxyPasswordTooLong(proxy)
	}
	passBytes := []byte(pass)
	defer clear(passBytes)
	conn, _, err = socks5ConnectOnce(ctx, base, proxy, addr, atyp, addrPayload, port, passBytes, true, stepTimeout, hooks)
	return conn, err
}

// socks5ConnectOnce dials a fresh TCP connection to proxy and runs SOCKS5 greeting, optional RFC 1929
// authentication (if havePass is true), and CONNECT. If the server selects 0x02 and havePass is false,
// it closes the socket and returns (nil, true, nil) so the caller can prompt without holding an idle socket.
func socks5ConnectOnce(
	ctx context.Context,
	base DialFunc,
	proxy Proxy,
	addr string,
	atyp byte,
	addrPayload []byte,
	port int,
	pass []byte,
	havePass bool,
	stepTimeout time.Duration,
	hooks *proxyAuthHooks,
) (net.Conn, bool, error) {
	conn, err := dialProxyTCP(ctx, base, proxy, stepTimeout)
	if err != nil {
		return nil, false, err
	}
	stop := context.AfterFunc(ctx, func() { conn.Close() })
	keep := false
	defer func() {
		stop()
		if !keep {
			conn.Close()
		}
	}()

	// Step 1: method negotiation. Offer username/password (0x02) only when the route names a username.
	var greeting []byte
	if proxy.Username == "" {
		greeting = []byte{0x05, 0x01, 0x00}
	} else {
		greeting = []byte{0x05, 0x02, 0x00, 0x02}
	}
	_ = conn.SetDeadline(time.Now().Add(stepTimeout))
	if _, err := conn.Write(greeting); err != nil {
		return nil, false, proxyIOErr(ctx, proxy, "SOCKS5", err)
	}
	var methodReply [2]byte
	if _, err := io.ReadFull(conn, methodReply[:]); err != nil {
		return nil, false, proxyIOErr(ctx, proxy, "SOCKS5", err)
	}
	if methodReply[0] != 0x05 {
		return nil, false, errProxyProtocol(proxy, "SOCKS5")
	}

	// Step 2: optional RFC 1929 username/password sub-negotiation.
	switch methodReply[1] {
	case 0x00:
		// No authentication required.
	case 0x02:
		if proxy.Username == "" {
			return nil, false, errProxyProtocol(proxy, "SOCKS5")
		}
		if !havePass {
			return nil, true, nil
		}
		if len(pass) > 255 {
			hooks.drop()
			return nil, false, errProxyPasswordTooLong(proxy)
		}
		authReq := make([]byte, 0, 3+len(proxy.Username)+len(pass))
		authReq = append(authReq, 0x01, byte(len(proxy.Username)))
		authReq = append(authReq, proxy.Username...)
		authReq = append(authReq, byte(len(pass)))
		authReq = append(authReq, pass...)
		_ = conn.SetDeadline(time.Now().Add(stepTimeout))
		_, werr := conn.Write(authReq)
		clear(authReq)
		if werr != nil {
			return nil, false, proxyIOErr(ctx, proxy, "SOCKS5", werr)
		}
		var authReply [2]byte
		if _, err := io.ReadFull(conn, authReply[:]); err != nil {
			return nil, false, proxyIOErr(ctx, proxy, "SOCKS5", err)
		}
		if authReply[0] != 0x01 {
			return nil, false, errProxyProtocol(proxy, "SOCKS5")
		}
		if authReply[1] != 0x00 {
			hooks.reject()
			return nil, false, errProxyAuthRefused(proxy)
		}
		hooks.accept(ctx, pass)
	case 0xff:
		if proxy.Username == "" {
			return nil, false, errProxyAuthRequired(proxy)
		}
		return nil, false, errProxyAuthMethodsRefused(proxy)
	default:
		return nil, false, errProxyProtocol(proxy, "SOCKS5")
	}

	// Step 3: CONNECT request.
	req := make([]byte, 0, 6+len(addrPayload))
	req = append(req, 0x05, 0x01, 0x00, atyp)
	req = append(req, addrPayload...)
	req = append(req, byte(port>>8), byte(port))
	_ = conn.SetDeadline(time.Now().Add(stepTimeout))
	if _, err := conn.Write(req); err != nil {
		return nil, false, proxyIOErr(ctx, proxy, "SOCKS5", err)
	}
	var hdr [4]byte
	if _, err := io.ReadFull(conn, hdr[:]); err != nil {
		return nil, false, proxyIOErr(ctx, proxy, "SOCKS5", err)
	}
	if hdr[0] != 0x05 {
		return nil, false, errProxyProtocol(proxy, "SOCKS5")
	}
	if hdr[1] != 0x00 {
		return nil, false, errProxyConnectRefused(proxy, addr, socks5ReplyReason(hdr[1]))
	}
	// Drain BND.ADDR and BND.PORT before handing the stream to SSH.
	var drainLen int
	switch hdr[3] {
	case 0x01:
		drainLen = 4 + 2
	case 0x04:
		drainLen = 16 + 2
	case 0x03:
		var n [1]byte
		if _, err := io.ReadFull(conn, n[:]); err != nil {
			return nil, false, proxyIOErr(ctx, proxy, "SOCKS5", err)
		}
		drainLen = int(n[0]) + 2
	default:
		return nil, false, errProxyProtocol(proxy, "SOCKS5")
	}
	drain := make([]byte, drainLen)
	if _, err := io.ReadFull(conn, drain); err != nil {
		return nil, false, proxyIOErr(ctx, proxy, "SOCKS5", err)
	}

	_ = conn.SetDeadline(time.Time{})
	keep = true
	return conn, false, nil
}

func socks5ReplyReason(rep byte) string {
	switch rep {
	case 0x01:
		return "general SOCKS server failure"
	case 0x02:
		return "connection not allowed by ruleset"
	case 0x03:
		return "network unreachable"
	case 0x04:
		return "host unreachable"
	case 0x05:
		return "connection refused"
	case 0x06:
		return "TTL expired"
	case 0x07:
		return "command not supported"
	case 0x08:
		return "address type not supported"
	default:
		return "SOCKS5 error " + strconv.Itoa(int(rep))
	}
}

// maxProxyHeaderBytes caps the HTTP CONNECT response headers read from a proxy.
const maxProxyHeaderBytes = 16 << 10

func encodeBasicAuth(username string, pass []byte) []byte {
	creds := make([]byte, 0, len(username)+1+len(pass))
	creds = append(creds, username...)
	creds = append(creds, ':')
	creds = append(creds, pass...)
	auth := make([]byte, base64.StdEncoding.EncodedLen(len(creds)))
	base64.StdEncoding.Encode(auth, creds)
	clear(creds)
	return auth
}

// dialHTTP connects to addr through a plain HTTP CONNECT proxy (RFC 9110 §9.3.6).
// When the proxy answers 407 and the route names a username, the password question is asked once
// and the CONNECT is retried on a fresh connection with Proxy-Authorization: Basic. An accepted
// password is held in memory for retries of the same login and never persisted.
func dialHTTP(ctx context.Context, base DialFunc, proxy Proxy, addr string, stepTimeout time.Duration, hooks *proxyAuthHooks) (net.Conn, error) {
	if _, _, err := splitTargetAddr(addr); err != nil {
		return nil, err
	}
	if proxy.Username != "" {
		if cachedPass, ok := hooks.cached(); ok {
			defer clear(cachedPass)
			auth := encodeBasicAuth(proxy.Username, cachedPass)
			conn, status, err := httpConnectOnce(ctx, base, proxy, addr, auth, stepTimeout)
			clear(auth)
			if err != nil {
				return nil, err
			}
			if conn != nil {
				hooks.accept(ctx, cachedPass)
				return conn, nil
			}
			if status == 407 {
				hooks.reject()
				return nil, errProxyHTTPAuthRefused(proxy, status)
			}
			hooks.accept(ctx, cachedPass)
			return nil, errProxyHTTPRefused(proxy, addr, status)
		}
	}

	conn, status, err := httpConnectOnce(ctx, base, proxy, addr, nil, stepTimeout)
	if err != nil {
		return nil, err
	}
	if conn != nil {
		return conn, nil
	}
	if status == 407 {
		if proxy.Username == "" {
			return nil, errProxyHTTPAuthRequired(proxy, status)
		}
		pass, err := hooks.ask(ctx)
		if err != nil {
			return nil, err
		}
		passBytes := []byte(pass)
		defer clear(passBytes)
		auth := encodeBasicAuth(proxy.Username, passBytes)
		conn, status, err = httpConnectOnce(ctx, base, proxy, addr, auth, stepTimeout)
		clear(auth)
		if err != nil {
			return nil, err
		}
		if conn != nil {
			hooks.accept(ctx, passBytes)
			return conn, nil
		}
		if status == 407 {
			hooks.reject()
			return nil, errProxyHTTPAuthRefused(proxy, status)
		}
		// Proxy accepted credentials (did not return 407) before refusing CONNECT (e.g. 502/403).
		hooks.accept(ctx, passBytes)
	}
	return nil, errProxyHTTPRefused(proxy, addr, status)
}

// httpConnectOnce sends one HTTP/1.1 CONNECT request and reads its response status and headers.
// On a 2xx response it returns the tunnel connection (preserving any already-buffered bytes from the
// target) and a nil error. On any other valid HTTP status it closes the socket and returns (nil, status, nil).
func httpConnectOnce(ctx context.Context, base DialFunc, proxy Proxy, addr string, basicAuth []byte, stepTimeout time.Duration) (net.Conn, int, error) {
	conn, err := dialProxyTCP(ctx, base, proxy, stepTimeout)
	if err != nil {
		return nil, 0, err
	}
	stop := context.AfterFunc(ctx, func() { conn.Close() })
	keep := false
	defer func() {
		stop()
		if !keep {
			conn.Close()
		}
	}()

	req := make([]byte, 0, 64+2*len(addr)+len(basicAuth))
	req = append(req, "CONNECT "...)
	req = append(req, addr...)
	req = append(req, " HTTP/1.1\r\nHost: "...)
	req = append(req, addr...)
	req = append(req, "\r\n"...)
	if len(basicAuth) > 0 {
		req = append(req, "Proxy-Authorization: Basic "...)
		req = append(req, basicAuth...)
		req = append(req, "\r\n"...)
	}
	req = append(req, "\r\n"...)

	_ = conn.SetDeadline(time.Now().Add(stepTimeout))
	_, werr := conn.Write(req)
	clear(req)
	if werr != nil {
		return nil, 0, proxyIOErr(ctx, proxy, "HTTP CONNECT", werr)
	}

	br := bufio.NewReaderSize(conn, 4096)
	remaining := maxProxyHeaderBytes
	statusLine, err := readHTTPLine(br, &remaining)
	if err != nil {
		if errors.Is(err, errHeaderTooLarge) {
			return nil, 0, errProxyProtocol(proxy, "HTTP CONNECT")
		}
		return nil, 0, proxyIOErr(ctx, proxy, "HTTP CONNECT", err)
	}
	status, ok := parseHTTPStatusLine(statusLine)
	if !ok {
		return nil, 0, errProxyProtocol(proxy, "HTTP CONNECT")
	}
	for {
		line, err := readHTTPLine(br, &remaining)
		if err != nil {
			if errors.Is(err, errHeaderTooLarge) {
				return nil, 0, errProxyProtocol(proxy, "HTTP CONNECT")
			}
			return nil, 0, proxyIOErr(ctx, proxy, "HTTP CONNECT", err)
		}
		if line == "" {
			break
		}
		if !strings.Contains(line, ":") {
			return nil, 0, errProxyProtocol(proxy, "HTTP CONNECT")
		}
	}

	if status < 200 || status > 299 {
		return nil, status, nil
	}
	_ = conn.SetDeadline(time.Time{})
	var out net.Conn = conn
	if n := br.Buffered(); n > 0 {
		head := make([]byte, n)
		if _, err := io.ReadFull(br, head); err != nil {
			return nil, 0, proxyIOErr(ctx, proxy, "HTTP CONNECT", err)
		}
		out = &prefixConn{Conn: conn, head: head}
	}
	keep = true
	return out, status, nil
}

var errHeaderTooLarge = errors.New("rexssh: HTTP response headers exceed limit")

// readHTTPLine reads one CRLF- or LF-terminated line from br without exceeding *remaining bytes.
func readHTTPLine(br *bufio.Reader, remaining *int) (string, error) {
	var line []byte
	for {
		if *remaining <= 0 {
			return "", errHeaderTooLarge
		}
		frag, err := br.ReadSlice('\n')
		if len(frag) > *remaining {
			return "", errHeaderTooLarge
		}
		*remaining -= len(frag)
		line = append(line, frag...)
		if err == nil {
			break
		}
		if errors.Is(err, bufio.ErrBufferFull) {
			continue
		}
		return "", err
	}
	line = bytes.TrimSuffix(line, []byte("\n"))
	line = bytes.TrimSuffix(line, []byte("\r"))
	return string(line), nil
}

// parseHTTPStatusLine accepts HTTP/1.0 and HTTP/1.1 status lines with a three-digit status code.
func parseHTTPStatusLine(line string) (int, bool) {
	var rest string
	switch {
	case strings.HasPrefix(line, "HTTP/1.1 "):
		rest = line[len("HTTP/1.1 "):]
	case strings.HasPrefix(line, "HTTP/1.0 "):
		rest = line[len("HTTP/1.0 "):]
	default:
		return 0, false
	}
	if len(rest) < 3 {
		return 0, false
	}
	if len(rest) > 3 && rest[3] != ' ' {
		return 0, false
	}
	code := 0
	for i := range 3 {
		c := rest[i]
		if c < '0' || c > '9' {
			return 0, false
		}
		code = code*10 + int(c-'0')
	}
	if code < 100 || code > 599 {
		return 0, false
	}
	return code, true
}

// prefixConn delivers bytes already buffered during the HTTP CONNECT response before reading from Conn.
type prefixConn struct {
	net.Conn
	head []byte
}

func (c *prefixConn) Read(p []byte) (int, error) {
	if len(c.head) > 0 {
		n := copy(p, c.head)
		c.head = c.head[n:]
		if len(c.head) == 0 {
			c.head = nil
		}
		return n, nil
	}
	return c.Conn.Read(p)
}

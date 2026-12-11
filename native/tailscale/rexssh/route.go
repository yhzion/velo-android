package rexssh

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"slices"
	"strings"

	"golang.org/x/crypto/ssh"
)

// How a login is reached besides by its own address (#887, #888). The app keeps a route for an ssh login — its jump
// hosts in order and an optional SOCKS5 or HTTP CONNECT proxy (#886, Kotlin's SshRoute) — and gives it to the pool
// before a connection uses it (SetRoute). The pool keeps routes in memory only. A proxy carries the first TCP
// connection of the route (to the target, or to the first jump host when the route also has jumps); jump hosts then
// chain over direct-tcpip channels, as OpenSSH's ProxyJump does.

// routeJSON is the JSON the app keeps for a login's route: its jump hosts in order (each a login as ParseTarget reads
// it, with its ssh:// when picked from the saved remotes or without when typed) and an optional proxy object (or URL
// string).
type routeJSON struct {
	Jumps []string        `json:"jumps"`
	Proxy json.RawMessage `json:"proxy"`
}

// sshRoute is what SetRoute keeps for a target: its jump hosts in order, its parsed proxy, or the malformed *Error
// recorded when a stored route carried a proxy the pool cannot use (so the login fails closed with malformed instead
// of dialing directly).
type sshRoute struct {
	jumps    []Target
	proxy    *Proxy
	proxyErr *Error
}

// SetRoute sets the jump hosts and proxy the target is reached through, from that JSON: each hop canonicalised as
// ParseTarget canonicalises a login. "" clears the target's route, and so does a record with neither jump hosts nor
// proxy: the target is reached by its own address, as one with no route is. An error in the locator, the JSON syntax,
// or a jump host (a hop ParseTarget refuses, or the target itself) leaves the route as it was. A malformed proxy in
// an otherwise valid route record is recorded so that logins fail with malformed rather than bypassing the proxy (#888).
// A login takes its target's route when it starts: one under way, and the connections already open, keep theirs.
func (p *Pool) SetRoute(locator, js string) error {
	t, err := ParseTarget(locator)
	if err != nil {
		return err
	}
	var jumps []Target
	var proxy *Proxy
	var proxyErr *Error
	if strings.TrimSpace(js) != "" {
		var r routeJSON
		if err := json.Unmarshal([]byte(js), &r); err != nil {
			return fmt.Errorf("rexssh: the route is not the app's record: %w", err)
		}
		for _, hop := range r.Jumps {
			h, err := ParseTarget(hopLocator(hop))
			if err != nil {
				return fmt.Errorf("rexssh: jump host %q: %w", hop, err)
			}
			if h.String() == t.String() {
				return fmt.Errorf("rexssh: %s is reached through itself", t)
			}
			jumps = append(jumps, h)
		}
		proxy, proxyErr = parseProxyJSON(r.Proxy)
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	p.releaseProxyPassLocked(t.String())
	if len(jumps) == 0 && proxy == nil && proxyErr == nil {
		delete(p.routes, t.String())
	} else {
		p.routes[t.String()] = sshRoute{jumps: jumps, proxy: proxy, proxyErr: proxyErr}
	}
	return nil
}

// Jumps is the target's route, as SetRoute set it: its jump hosts in order, none for a target reached by its own
// address. Errors are ParseTarget's.
func (p *Pool) Jumps(locator string) ([]Target, error) {
	t, err := ParseTarget(locator)
	if err != nil {
		return nil, err
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	return slices.Clone(p.routes[t.String()].jumps), nil
}

// Proxy is the proxy SetRoute set for locator, and whether one is set. Errors are ParseTarget's.
func (p *Pool) Proxy(locator string) (Proxy, bool, error) {
	t, err := ParseTarget(locator)
	if err != nil {
		return Proxy{}, false, err
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if r := p.routes[t.String()]; r.proxy != nil {
		return *r.proxy, true, nil
	}
	return Proxy{}, false, nil
}

// routeOf is the stored route for key (Target.String).
func (p *Pool) routeOf(key string) sshRoute {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.routes[key]
}

// hasRoute reports whether key has any jump hosts, a proxy, or a recorded malformed-proxy error stored.
func (p *Pool) hasRoute(key string) bool {
	r := p.routeOf(key)
	return len(r.jumps) > 0 || r.proxy != nil || r.proxyErr != nil
}

// hopLocator is the jump host as ParseTarget reads a login: with ssh:// before it when the app kept it without.
func hopLocator(hop string) string {
	if len(hop) >= len("ssh://") && strings.EqualFold(hop[:len("ssh://")], "ssh://") {
		return hop
	}
	return "ssh://" + hop
}

// approach is how a login reaches its host.
type approach int

const (
	byRoute    approach = iota // by the target's stored route: its proxy and/or jump hosts, else by its own address
	byAddress                  // by its own address, whatever route is stored for it: the first jump host without a proxy
	overStream                 // over the stream given with it, a direct-tcpip channel from the hop before: a later one
	overConn                   // over the connection given with it (from a proxy dial), riding on no hop: the first jump host through a proxy
)

// under is the connection the target's handshake runs on, the connections the login holds while it lasts and its
// connection after (none for a host reached without jump hosts), and whether the connection was reached through a
// route (proxy or jump hosts, so its handshake keeps the full connect timeout). Over a stream that a jump host opened
// (overStream), it rides on via, with the rider the chain took on via, which is the login's from now; overConn uses
// the proxied TCP connection without riding on another connection; byRoute follows the target's stored route (failing
// closed on a malformed proxy, chaining through jump hosts with any proxy carrying the first connection, or dialing
// directly through the proxy when there are no jumps). A connection held is let go by the login when it fails
// (Pool.letGo), and by its connection once that ends.
func (p *Pool) under(ctx context.Context, tg *target, how approach, stream net.Conn, via *sshConn) (raw net.Conn, rides []*sshConn, routed bool, err error) {
	switch how {
	case overStream:
		return stream, []*sshConn{via}, true, nil
	case overConn:
		return stream, nil, true, nil
	case byRoute:
		r := p.routeOf(tg.key)
		if r.proxyErr != nil {
			return nil, nil, true, r.proxyErr
		}
		if len(r.jumps) > 0 {
			raw, rides, err = p.chain(ctx, tg, r.jumps, r.proxy)
			return raw, rides, true, err
		}
		if r.proxy != nil {
			dial := p.proxyDialer(*r.proxy, tg.t)
			raw, err = dial(ctx, "tcp", tg.t.hostPort())
			if err != nil {
				if ctx.Err() != nil {
					return nil, nil, true, errClosedBeforeLogin(tg.t)
				}
				return nil, nil, true, err
			}
			return raw, nil, true, nil
		}
	}
	// No proxy and no jump hosts (or byAddress): TCP goes to the target's own address, within the connect timeout.
	dctx, cancel := context.WithTimeout(ctx, p.connectTimeout)
	raw, err = p.dial(dctx, "tcp", tg.t.hostPort())
	cancel()
	if err != nil {
		if ctx.Err() != nil {
			return nil, nil, false, errClosedBeforeLogin(tg.t)
		}
		return nil, nil, false, errUnreachable(tg.t)
	}
	return raw, nil, false, nil
}

// chain reaches the target through its route's jump hosts, in order, with any proxy carrying the first TCP connection
// (#888). The chain starts at the last hop that is connected already: each one after it is logged in over a
// direct-tcpip channel from the one before, unless it has a connection live already, and the stream returned is the
// channel from the last to the target's own address, for the target's handshake. A hop before the one the chain starts
// at is reached for nothing: not dialed, not asked, so one that is out of reach now does not stop a target whose later
// hops are connected. The last hop's connection comes back held (rides), for the target's login to let go of, or its
// connection to keep.
//
// Who holds what. A rider is counted on a connection, never on a target: each hop's connection is ridden by the
// chain while it goes through it, and by the next hop's connection or the target's after (sshConn.rides). When the
// last rider of a connection lets go, it closes, unless it is its target's own connection (target.conn) and the
// target is reached for its own sake (target.own); that one goes with the target when nothing keeps it (Pool.settle).
// So the hops a chain went through are nobody's once what rode on them ended, unless another target rides on them
// too, or the hop is a remote of its own. Of two logins to one hop, the hop's own remote's and a chain's, each
// connection is held by what rides on it alone (Pool.runLogin).
//
// Every hop is logged in to as a hop: by its own address (or through the route's proxy for the first hop), or over a
// channel this chain opened. Never over the hop's own route, which may name this chain's target back (two saved
// remotes, each the other's jump host) and wait for it for good. So a login under way is joined only when it was
// started as this chain's hop login is (Pool.loggedInAs), and a route that names a hop twice, a ring of its own, is
// refused.
//
// A hop is a target of the pool like any other, so a connection to it is shared (with the hop's own remote too), its
// login asks its questions under the hop's own name and offers the pool's identities, and a failure of it is the
// hop's own error, saying which jump host it is about: the target's connection is what shows it. Each dial, login
// and channel keeps the pool's own time for a step, and everything ends when the target is forgotten or the pool
// closed (ctx).
func (p *Pool) chain(ctx context.Context, tg *target, jumps []Target, proxy *Proxy) (stream net.Conn, rides []*sshConn, err error) {
	seen := make(map[string]bool, len(jumps))
	for _, hop := range jumps {
		if seen[hop.String()] {
			return nil, nil, errRouteRepeats(tg.t, hop)
		}
		seen[hop.String()] = true
	}
	// The chain starts at the last hop connected already (Pool.hopLive holds nothing): the ones before it are not in
	// the way of the rest.
	start := len(jumps) - 1
	for start > 0 && p.hopLive(jumps[start]) == nil {
		start--
	}
	return p.chainFrom(ctx, tg, jumps, proxy, start)
}

func (p *Pool) chainFrom(ctx context.Context, tg *target, jumps []Target, proxy *Proxy, start int) (stream net.Conn, rides []*sshConn, err error) {
	var held []*sshConn // a rider on each, the chain's: let go as the next hop takes holding over, or on failure
	var prev *sshConn   // the connection of the hop before, that the next stream goes through
	giveUp := func(cause error) (net.Conn, []*sshConn, error) {
		p.letGo(held)
		return nil, nil, cause
	}
	for i := start; i < len(jumps); i++ {
		hop := jumps[i]
		htg := p.hop(hop)
		if next := p.takeLive(htg); next != nil {
			p.unlook(htg)
			if at := slices.Index(held, prev); i != start && at >= 0 { // reached already: the hop before is not needed for it
				held = slices.Delete(held, at, at+1)
				p.unride(prev)
			}
			prev = next
			held = append(held, next)
			continue
		}
		if i == start && i > 0 {
			// The connection the start was chosen for ended since. The chain starts over, from the first hop: one before
			// the start may be reached through the hops before it only, so none of them is skipped then.
			p.unlook(htg)
			start, i, prev = 0, -1, nil
			continue
		}
		how, toHop, via := byAddress, net.Conn(nil), (*sshConn)(nil)
		if prev != nil {
			if toHop, err = p.forward(ctx, prev, hop, jumps[i-1]); err != nil {
				p.unlook(htg)
				return giveUp(err)
			}
			how, via = overStream, prev
		} else if proxy != nil {
			dial := p.proxyDialer(*proxy, tg.t)
			if toHop, err = dial(ctx, "tcp", hop.hostPort()); err != nil {
				p.unlook(htg)
				return giveUp(err)
			}
			how = overConn
		}
		next, started, err := p.loggedInAs(ctx, htg, how, toHop, via)
		p.unlook(htg)
		if started {
			// The login holds via from now, with the chain's rider, and lets go of it itself: by its connection riding on it,
			// or when it fails.
			if at := slices.Index(held, via); via != nil && at >= 0 {
				held = slices.Delete(held, at, at+1)
			}
		}
		if err != nil {
			if ctx.Err() != nil {
				return giveUp(ctx.Err())
			}
			var e *Error
			if errors.As(err, &e) && e.Hop == "" { // one that names a hop already names the right one
				err = errAtHop(hop, e)
			}
			return giveUp(err)
		}
		held = append(held, next)
		prev = next
	}
	if stream, err = p.forward(ctx, prev, tg.t, jumps[len(jumps)-1]); err != nil {
		return giveUp(err)
	}
	p.letGo(held[:len(held)-1]) // nothing rides on these: the chain is done with them
	return stream, []*sshConn{prev}, nil
}

// forward opens a direct-tcpip channel from c, the logged-in jump host through, to to's own address, within
// channelTimeout: a host that keeps its connection alive but never answers the open would hold the chain for good, and
// no question is asked meanwhile. A channel opened after ctx ended is closed, not left behind.
func (p *Pool) forward(ctx context.Context, c *sshConn, to, through Target) (net.Conn, error) {
	fctx, cancel := context.WithTimeout(ctx, p.channelTimeout)
	defer cancel()
	conn, err := c.client.DialContext(fctx, "tcp", to.hostPort())
	switch {
	case err == nil:
		return conn, nil
	case ctx.Err() != nil:
		return nil, ctx.Err()
	case fctx.Err() != nil:
		return nil, errHopSilent(through)
	}
	var refused *ssh.OpenChannelError
	if errors.As(err, &refused) {
		reason := hostWords(refused.Message)
		if reason == "open failed" { // OpenSSH's answer, the same for a policy that refuses and for a port nobody listens on
			reason = ""
		}
		return nil, errHopUnreachable(to, through, reason)
	}
	return nil, errHopLost(to, through)
}

// hop is the login hop as a target of the pool (#887): made as target makes one, but not as anybody's own target
// (target.own), and looked up: the chain is counted among those between looking it up and taking its connection
// (target.pending), so that the target is not dropped under it meanwhile. What a chain holds is a rider on a
// connection, taken as the connection is (Pool.takeLive, Pool.loggedInAs) and given back by Pool.unlook's settle.
func (p *Pool) hop(t Target) *target {
	key := t.String()
	p.mu.Lock()
	defer p.mu.Unlock()
	tg := p.targets[key]
	if tg == nil {
		tg = newTarget(t)
		p.targets[key] = tg
	}
	tg.mu.Lock()
	tg.pending++
	tg.mu.Unlock()
	return tg
}

// unlook is the end of a lookup (Pool.hop): what the chain took of the target by then is held by riders, and the target
// is dropped if nothing keeps it.
func (p *Pool) unlook(tg *target) {
	tg.mu.Lock()
	tg.pending--
	tg.mu.Unlock()
	p.settle(tg)
}

// hopLive is the connection of the login hop while one is live already, else nil. Nothing is made and nothing held:
// the chain looks for where it starts before it holds anything (Pool.chain), and takes the connection it finds after.
func (p *Pool) hopLive(t Target) *sshConn {
	p.mu.Lock()
	tg := p.targets[t.String()]
	p.mu.Unlock()
	if tg == nil {
		return nil
	}
	return tg.live()
}

// takeLive is the target's own connection while one is live, with a rider counted for the caller, else nil. Under the
// target's lock, so that a connection found has its rider before anything can let the last one go (Pool.unride).
func (p *Pool) takeLive(tg *target) *sshConn {
	tg.mu.Lock()
	defer tg.mu.Unlock()
	if c := tg.conn; c != nil && c.alive() {
		c.riders++
		return c
	}
	return nil
}

// letGo is the end of each rider in cs: whoever held them no longer reaches its target through them.
func (p *Pool) letGo(cs []*sshConn) {
	for _, c := range cs {
		p.unride(c)
	}
}

// live is the target's own connection while it is alive, else nil. Nothing is held: for the target's own remote, whose
// streams go by it because the target is reached for its own sake (target.own).
func (tg *target) live() *sshConn {
	tg.mu.Lock()
	defer tg.mu.Unlock()
	if c := tg.conn; c != nil && c.alive() {
		return c
	}
	return nil
}

// unride takes one rider from c, a connection that was a jump host's (#887). One that is not its target's own
// connection (target.conn) is one chain's alone, a second login's: closed when its last rider lets go. The target's
// own connection goes with the target when nothing keeps it (Pool.settle).
func (p *Pool) unride(c *sshConn) {
	tg := c.tg
	tg.mu.Lock()
	c.riders--
	if c != tg.conn {
		drop := c.riders == 0
		if drop {
			delete(tg.others, c)
		}
		tg.mu.Unlock()
		if drop {
			c.close()
			p.settle(tg)
		}
		return
	}
	tg.mu.Unlock()
	p.settle(tg)
}

// settle drops what nothing keeps of the target: its own connection when no rider and no remote holds it, and the
// target itself once no connection, login or pending lookup stays on it. What else it holds stays with its own
// riders: each connection another login made (others) is its chains' alone until the last of them lets go.
func (p *Pool) settle(tg *target) {
	p.mu.Lock()
	tg.mu.Lock()
	var c *sshConn
	if tg.conn != nil && tg.conn.riders == 0 && !tg.own && tg.login == nil && tg.ownLogin == nil && tg.pending == 0 {
		c, tg.conn = tg.conn, nil
	}
	empty := !tg.own && tg.conn == nil && len(tg.others) == 0 && tg.login == nil && tg.ownLogin == nil && tg.pending == 0
	if empty {
		if p.targets[tg.key] == tg { // only the target the pool still keeps under its key: a target let go of earlier, replaced by a later chain's, takes nothing of the new one
			delete(p.targets, tg.key)
		}
		delete(p.left, tg)
	}
	tg.mu.Unlock()
	p.mu.Unlock()
	if c != nil {
		c.close()
	}
	if empty {
		tg.cancel()
	}
}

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
// it, with or without ssh://) and an optional proxy object (or URL string).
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
	overConn                   // over the connection given with it (from a proxy dial), holding no hop: the first jump host through a proxy
)

// under is the connection the target's handshake runs on, the jump hosts the login holds while it lasts and its
// connection after (nil for a host reached without jump hosts), and whether the connection was reached through a
// route (proxy or jump hosts, so its handshake keeps the full connect timeout). Over a stream that a jump host opened
// (overStream), it rides on that hop, via, and holds it; overConn uses the proxied TCP connection without riding on
// another target; byRoute follows the target's stored route (failing closed on a malformed proxy, chaining through
// jump hosts with any proxy carrying the first hop, or dialing directly through the proxy when there are no jumps).
// A hop held is let go by the login when it fails (Pool.letGo), and by its connection once that ends.
func (p *Pool) under(tg *target, how approach, stream net.Conn, via *target) (raw net.Conn, hops []*target, routed bool, err error) {
	switch how {
	case overStream:
		p.ride(via) // held from now: by this login, then by its connection (Pool.letGo)
		return stream, []*target{via}, true, nil
	case overConn:
		return stream, nil, true, nil
	case byRoute:
		r := p.routeOf(tg.key)
		if r.proxyErr != nil {
			return nil, nil, true, r.proxyErr
		}
		if len(r.jumps) > 0 {
			raw, hops, err = p.chain(tg, r.jumps, r.proxy)
			return raw, hops, true, err
		}
		if r.proxy != nil {
			dial := p.proxyDialer(*r.proxy, tg.t)
			raw, err = dial(tg.ctx, "tcp", tg.t.hostPort())
			if err != nil {
				if tg.ctx.Err() != nil {
					return nil, nil, true, errClosedBeforeLogin(tg.t)
				}
				return nil, nil, true, err
			}
			return raw, nil, true, nil
		}
	}
	// No proxy and no jump hosts (or byAddress): TCP goes directly to the target's own address within connectTimeout.
	dctx, cancel := context.WithTimeout(tg.ctx, p.connectTimeout)
	raw, err = p.dial(dctx, "tcp", tg.t.hostPort())
	cancel()
	if err != nil {
		if tg.ctx.Err() != nil {
			return nil, nil, false, errClosedBeforeLogin(tg.t)
		}
		return nil, nil, false, errUnreachable(tg.t)
	}
	return raw, nil, false, nil
}

// chain reaches the target through its route's jump hosts, in order: the first is dialed by its own address (or
// through proxy when non-nil, #888) and logged in; each one after is logged in over a direct-tcpip channel from the
// one before, unless it has a connection live already; and the stream returned is the channel from the last to the
// target's own address, for the target's handshake. That last hop comes back held (hops), for the target's login to
// let go of, or its connection to keep.
//
// A hop is a target of the pool like any other, so a connection to it is shared (with the hop's own remote too), its
// login asks its questions under the hop's own name and offers the pool's identities, and a failure of it is the
// hop's own error, saying which jump host it is about: the target's connection is what shows it.
//
// Who holds a hop: a connection holds the one it rides on, and the chain holds each from before its login until the
// connection after rides on it, or lets go when it fails. So when the target is forgotten, or its login or its
// connection ends, the chain lets go, and a hop nobody holds and nobody reaches for its own sake is dropped, with the
// connection riding on it (Pool.unride): the hops a chain opened are nobody's once what rode on them ended, unless
// another target rides on them too, or the hop is a remote of its own. Each dial, login and channel keeps the pool's
// own time for a step, and everything ends when the target is forgotten or the pool closed (tg.ctx).
func (p *Pool) chain(tg *target, jumps []Target, proxy *Proxy) (stream net.Conn, hops []*target, err error) {
	ctx := tg.ctx
	var held []*target // the hops this chain holds, and no connection rides on yet
	var c *sshConn     // the connection of the hop before, that the next stream goes through
	giveUp := func(cause error) (net.Conn, []*target, error) {
		p.letGo(held)
		return nil, nil, cause
	}
	for i, hop := range jumps {
		htg := p.hop(hop)
		p.ride(htg)
		held = append(held, htg)
		how, toHop, via := byAddress, net.Conn(nil), (*target)(nil)
		if i == 0 && proxy != nil {
			if next := htg.live(); next != nil {
				c = next
				continue // reached already: no second proxy dial needed
			}
			dial := p.proxyDialer(*proxy, tg.t)
			if toHop, err = dial(ctx, "tcp", hop.hostPort()); err != nil {
				return giveUp(err)
			}
			how = overConn
		} else if i > 0 {
			if next := htg.live(); next != nil {
				c = next
				continue // reached already: the hop before is not needed for it
			}
			if toHop, err = p.forward(ctx, c, hop, jumps[i-1]); err != nil {
				return giveUp(err)
			}
			how, via = overStream, held[len(held)-2]
		}
		if c, err = p.loggedInAs(ctx, htg, how, toHop, via); err != nil {
			if ctx.Err() != nil {
				return giveUp(ctx.Err())
			}
			var e *Error
			if errors.As(err, &e) {
				err = errAtHop(hop, e)
			}
			return giveUp(err)
		}
		if via != nil && slices.Contains(c.hops, via) { // the hop's connection rides on the one before: it holds it now
			p.unride(via)
			held = slices.Delete(held, len(held)-2, len(held)-1)
		}
	}
	last := held[len(held)-1]
	if stream, err = p.forward(ctx, c, tg.t, jumps[len(jumps)-1]); err != nil {
		return giveUp(err)
	}
	p.letGo(held[:len(held)-1]) // nothing rides on these: the chain is done with them
	return stream, []*target{last}, nil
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

// hop is the target of a jump host (#887): made as target makes one, but not as anybody's own target (target.own).
func (p *Pool) hop(t Target) *target {
	key := t.String()
	p.mu.Lock()
	defer p.mu.Unlock()
	tg := p.targets[key]
	if tg == nil {
		ctx, cancel := context.WithCancel(context.Background())
		tg = &target{t: t, key: key, ctx: ctx, cancel: cancel}
		p.targets[key] = tg
	}
	return tg
}

// ride holds tg's connection for a login that rides on it, from before that login waits for it: a hop held is not
// dropped meanwhile (Pool.unride).
func (p *Pool) ride(tg *target) {
	tg.mu.Lock()
	tg.riders++
	tg.mu.Unlock()
}

// letGo is the end of ride for each of hops: their holder no longer reaches its target through them.
func (p *Pool) letGo(hops []*target) {
	for _, tg := range hops {
		p.unride(tg)
	}
}

// live is the target's connection while it is alive, else nil.
func (tg *target) live() *sshConn {
	tg.mu.Lock()
	defer tg.mu.Unlock()
	if c := tg.conn; c != nil && c.alive() {
		return c
	}
	return nil
}

// unride takes one holder from tg, a jump host (#887): left with none, and reached for its own sake by nobody
// (target.own), the hop is dropped as a forgotten target is, with a login of it under way and its questions, and the
// next chain through it logs in to it afresh. So the hops a chain opened are nobody's once what rode on them ended,
// unless another target rides on them too, or the hop is a remote of its own. Own and riders are read together, under
// the pool's lock, as target sets the one.
func (p *Pool) unride(tg *target) {
	drop := false
	p.mu.Lock()
	tg.mu.Lock()
	tg.riders--
	if drop = tg.riders == 0 && !tg.own; drop {
		delete(p.targets, tg.key)
	}
	tg.mu.Unlock()
	p.mu.Unlock()
	if drop {
		tg.shut()
	}
}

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

// How a login is reached besides by its own address (#887). The app keeps a route for an ssh login, its jump hosts in
// order (#886, Kotlin's SshRoute), and gives it to the pool before a connection uses it (SetRoute): a login of that
// target then goes through the jump hosts, as OpenSSH's ProxyJump does. The pool keeps routes in memory only. A proxy
// the route names is not read here: #888 dials through it.

// routeJSON is the JSON the app keeps for a login's route: the jump hosts, in order. Each is a login as ParseTarget
// reads it, with its ssh:// (one picked from the saved remotes) or without (one typed). The proxy the record may name
// has no field here: nothing reads it until #888.
type routeJSON struct {
	Jumps []string `json:"jumps"`
}

// SetRoute sets the jump hosts the target is reached through, in order, from that JSON: each canonicalised as
// ParseTarget canonicalises a login. "" clears the target's route, and so does a record with no jump host: the target
// is reached by its own address, as one with no route is. An error (a locator or a jump host ParseTarget refuses, a
// jump host that is the target itself, text that is not the app's record) leaves the route as it was. A login takes
// its target's route when it starts: one under way, and the connections already open, keep theirs.
func (p *Pool) SetRoute(locator, js string) error {
	t, err := ParseTarget(locator)
	if err != nil {
		return err
	}
	var jumps []Target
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
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if len(jumps) == 0 {
		delete(p.routes, t.String())
	} else {
		p.routes[t.String()] = jumps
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
	return slices.Clone(p.routes[t.String()]), nil
}

// jumps is the route stored for the target under key (Target.String), and whether it has a jump host in it.
func (p *Pool) jumps(key string) ([]Target, bool) {
	p.mu.Lock()
	defer p.mu.Unlock()
	jumps := p.routes[key]
	return jumps, len(jumps) > 0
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
	byRoute    approach = iota // by the target's stored route: through its jump hosts, else by its own address
	byAddress                  // by its own address, whatever route is stored for it: the first jump host of a chain
	overStream                 // over the stream given with it, a direct-tcpip channel from the hop before: a later one
)

// under is the connection the target's handshake runs on, and the jump hosts the login holds while it lasts, and its
// connection after (nil for a host reached by its own address): reached as how says. Over a stream that a jump host
// opened (overStream), it rides on that hop, via, and holds it; by a route, the hops are the chain's (Pool.chain). A
// hop held is let go by the login when it fails (Pool.letGo), and by its connection once that ends.
func (p *Pool) under(tg *target, how approach, stream net.Conn, via *target) (raw net.Conn, hops []*target, err error) {
	switch how {
	case overStream:
		via.ride() // held from now: by this login, then by its connection (Pool.letGo)
		return stream, []*target{via}, nil
	case byRoute:
		if jumps, ok := p.jumps(tg.key); ok {
			return p.chain(tg, jumps)
		}
	}
	// TODO(#888): a route with a proxy has this, the first connection of the chain, made through the proxy's dialer.
	// TCP goes to the target's own address, within the connect timeout.
	dctx, cancel := context.WithTimeout(tg.ctx, p.connectTimeout)
	raw, err = p.dial(dctx, "tcp", tg.t.hostPort())
	cancel()
	if err != nil {
		if tg.ctx.Err() != nil {
			return nil, nil, errClosedBeforeLogin(tg.t)
		}
		return nil, nil, errUnreachable(tg.t)
	}
	return raw, nil, nil
}

// chain reaches the target through its route's jump hosts, in order. The chain starts at the last hop that is
// connected already: each one after it is logged in over a direct-tcpip channel from the one before, unless it has a
// connection live already, and the stream returned is the channel from the last to the target's own address, for the
// target's handshake. A hop before the one the chain starts at is reached for nothing: not dialed, not asked, so one
// that is out of reach now does not stop a target whose later hops are connected. That last hop comes back held
// (hops), for the target's login to let go of, or its connection to keep.
//
// Every hop is logged in to as a hop: by its own address, or over a channel this chain opened. Never over the hop's
// own route, which may name this chain's target back (two saved remotes, each the other's jump host) and wait for it
// for good. So a login under way is joined only when it was started as this chain's hop login is (Pool.loggedInAs),
// and a route that names a hop twice, a ring of its own, is refused.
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
func (p *Pool) chain(tg *target, jumps []Target) (stream net.Conn, hops []*target, err error) {
	ctx := tg.ctx
	var held []*target // the hops this chain holds, and no connection rides on yet
	var c *sshConn     // the connection of the hop before, that the next stream goes through
	var prev *target   // the hop c is the connection of, while the chain holds it
	giveUp := func(cause error) (net.Conn, []*target, error) {
		p.letGo(held)
		return nil, nil, cause
	}
	seen := make(map[string]bool, len(jumps))
	for _, hop := range jumps {
		if seen[hop.String()] {
			return giveUp(errRouteRepeats(tg.t, hop))
		}
		seen[hop.String()] = true
	}
	// The chain starts at the last hop connected already (Pool.hopLive holds nothing): the ones before it are not
	// in the way of the rest.
	from := len(jumps) - 1
	for from > 0 && p.hopLive(jumps[from]) == nil {
		from--
	}
	for i := from; i < len(jumps); i++ {
		hop := jumps[i]
		htg := p.hop(hop) // held from now, as it is taken
		held = append(held, htg)
		if next := htg.live(); next != nil {
			c, prev = next, htg // reached already: the hop before is not needed for it
			continue
		}
		how, toHop, via := byAddress, net.Conn(nil), (*target)(nil)
		if c != nil {
			if toHop, err = p.forward(ctx, c, hop, jumps[i-1]); err != nil {
				return giveUp(err)
			}
			how, via = overStream, prev
		}
		if c, err = p.loggedInAs(ctx, htg, how, toHop, via); err != nil {
			if ctx.Err() != nil {
				return giveUp(ctx.Err())
			}
			var e *Error
			if errors.As(err, &e) && e.Hop == "" { // one that names a hop already names the right one
				err = errAtHop(hop, e)
			}
			return giveUp(err)
		}
		if via != nil && slices.Contains(c.hops, via) { // the hop's connection rides on the one before: it holds it now
			p.unride(via)
			if at := slices.Index(held, via); at >= 0 {
				held = slices.Delete(held, at, at+1)
			}
		}
		prev = htg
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

// hop is the login hop as a target of the pool (#887), held once from now: made as target makes one, but not as
// anybody's own target (target.own). The rider is counted with the lookup, under the pool's lock: between two steps a
// chain could be given a hop that its last holder let go of meanwhile, a shut one (Pool.unride).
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
	tg.ride()
	return tg
}

// hopLive is the connection of the login hop while one is live already, else nil. Nothing is made and nothing held:
// the chain looks for where it starts before it holds anything (Pool.chain).
func (p *Pool) hopLive(t Target) *sshConn {
	p.mu.Lock()
	tg := p.targets[t.String()]
	p.mu.Unlock()
	if tg == nil {
		return nil
	}
	return tg.live()
}

// ride counts one rider of tg: a login or a connection that reaches its own target through it, a jump host of theirs.
// Called with the pool's lock held (Pool.hop), or for a hop the caller holds already (Pool.under).
func (tg *target) ride() {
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
//
// Only the hop the pool still keeps under its key is dropped. One let go of earlier was shut and left under its key
// by a later chain's own target: a release that comes in late for the old one takes nothing of the new one.
func (p *Pool) unride(tg *target) {
	drop := false
	p.mu.Lock()
	tg.mu.Lock()
	tg.riders--
	if drop = tg.riders == 0 && !tg.own && p.targets[tg.key] == tg; drop {
		delete(p.targets, tg.key)
	}
	tg.mu.Unlock()
	p.mu.Unlock()
	if drop {
		tg.shut()
	}
}

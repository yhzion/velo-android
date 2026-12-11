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

// under is the connection the target's handshake runs on, and the connections the login holds while it lasts and its
// connection after (none for a host reached by its own address): reached as how says. Over a stream that a jump host
// opened (overStream), it rides on via, with the rider the chain took on via, which is the login's from now. By a
// route, they are the chain's (Pool.chain). A connection held is let go by the login when it fails (Pool.letGo), and
// by its connection once that ends.
func (p *Pool) under(ctx context.Context, tg *target, how approach, stream net.Conn, via *sshConn) (raw net.Conn, rides []*sshConn, err error) {
	switch how {
	case overStream:
		return stream, []*sshConn{via}, nil
	case byRoute:
		if jumps, ok := p.jumps(tg.key); ok {
			return p.chain(ctx, tg, jumps)
		}
	}
	// TODO(#888): a route with a proxy has this, the first connection of the chain, made through the proxy's dialer.
	// TCP goes to the target's own address, within the connect timeout.
	dctx, cancel := context.WithTimeout(ctx, p.connectTimeout)
	raw, err = p.dial(dctx, "tcp", tg.t.hostPort())
	cancel()
	if err != nil {
		if ctx.Err() != nil {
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
// that is out of reach now does not stop a target whose later hops are connected. The last hop's connection comes
// back held (rides), for the target's login to let go of, or its connection to keep.
//
// Who holds what. A rider is counted on a connection, never on a target: each hop's connection is ridden by the
// chain while it goes through it, and by the next hop's connection or the target's after (sshConn.rides). When the
// last rider of a connection lets go, it closes, unless it is its target's own connection (target.conn) and the
// target is reached for its own sake (target.own); that one goes with the target when nothing keeps it (Pool.settle).
// So the hops a chain went through are nobody's once what rode on them ended, unless another target rides on them
// too, or the hop is a remote of its own. Of two logins to one hop, the hop's own remote's and a chain's, each
// connection is held by what rides on it alone (Pool.runLogin).
//
// Every hop is logged in to as a hop: by its own address, or over a channel this chain opened. Never over the hop's
// own route, which may name this chain's target back (two saved remotes, each the other's jump host) and wait for it
// for good. So a login under way is joined only when it was started as this chain's hop login is (Pool.loggedInAs),
// and a route that names a hop twice, a ring of its own, is refused.
//
// A hop is a target of the pool like any other, so a connection to it is shared (with the hop's own remote too), its
// login asks its questions under the hop's own name and offers the pool's identities, and a failure of it is the
// hop's own error, saying which jump host it is about: the target's connection is what shows it. Each dial, login
// and channel keeps the pool's own time for a step, and everything ends when the target is forgotten or the pool
// closed (ctx).
func (p *Pool) chain(ctx context.Context, tg *target, jumps []Target) (stream net.Conn, rides []*sshConn, err error) {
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
	return p.chainFrom(ctx, tg, jumps, start)
}

func (p *Pool) chainFrom(ctx context.Context, tg *target, jumps []Target, start int) (stream net.Conn, rides []*sshConn, err error) {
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

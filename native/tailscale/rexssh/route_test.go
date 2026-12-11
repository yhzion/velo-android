package rexssh

import (
	"context"
	"encoding/json"
	"errors"
	"net"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

// A target reached through jump hosts (#887). The chain of these tests is outer, a jump host reached by its own
// address; inner, one reached through it; and the target, reached through both. Every hop records where it was asked
// to forward (TcpForwards), and the test of the order has each hop forward to the next of the chain only.

type chain struct {
	outer, inner, target *testServer
}

// hostPort is where the test server s listens.
func hostPort(s *testServer) string { return net.JoinHostPort("127.0.0.1", strconv.Itoa(s.port)) }

// hop is the login of the test server s as a typed jump host: user@host:port.
func hop(s *testServer) string { return "rex@" + hostPort(s) }

// targetOf is the login of the test server s as ParseTarget canonicalises it.
func targetOf(t *testing.T, s *testServer) Target {
	t.Helper()
	target, err := ParseTarget(s.locator())
	if err != nil {
		t.Fatal(err)
	}
	return target
}

// newChain makes the three hosts, each with Rex, in the order the pool has to go through them.
func newChain(t *testing.T) *chain {
	t.Helper()
	c := &chain{outer: newTestServer(t), inner: newTestServer(t), target: newTestServer(t)}
	for _, s := range []*testServer{c.outer, c.inner, c.target} {
		s.install("rex")
	}
	return c
}

// record is the JSON the app keeps for a route: its jump hosts in order, and its proxy as given ("null" for none).
func record(proxy string, hops ...string) string {
	js, err := json.Marshal(routeJSON{Jumps: hops})
	if err != nil {
		panic(err)
	}
	return string(js[:len(js)-1]) + `,"proxy":` + proxy + `}`
}

func mustSetRoute(t *testing.T, p *Pool, locator, js string) {
	t.Helper()
	if err := p.SetRoute(locator, js); err != nil {
		t.Fatalf("SetRoute(%s, %s): %v", locator, js, err)
	}
}

// deadServer is the login of a port nobody listens on.
func deadServer(t *testing.T) string {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	port := ln.Addr().(*net.TCPAddr).Port
	ln.Close()
	return "ssh://rex@127.0.0.1:" + strconv.Itoa(port)
}

// goroutines is how many goroutines run a function whose qualified name holds mark, read from every goroutine's stack.
func goroutines(mark string) (n int) {
	buf := make([]byte, 1<<20)
	for {
		buf = buf[:runtime.Stack(buf, true)]
		if len(buf) < cap(buf) {
			break
		}
		buf = make([]byte, 2*cap(buf))
	}
	return strings.Count(string(buf), mark)
}

// noPoolGoroutineLeft fails unless the pool's logins and keepalives have all ended within 5 s: what a chain opened
// is nobody's once what rode on it ended.
func noPoolGoroutineLeft(t *testing.T) {
	t.Helper()
	waitFor(t, 5*time.Second, "the pool's logins and keepalives to end", func() bool {
		return goroutines("rexssh.(*Pool).runLogin")+goroutines("rexssh.(*Pool).keepalive") == 0
	})
}

func TestTwoJumpHostsReachTheTargetInOrder(t *testing.T) {
	c := newChain(t)
	p := newTestPool(t, t.TempDir(), trusting())
	// Each hop forwards to the next of the chain only: the pool cannot reach the target out of order.
	c.outer.set(func(s *testServer) { s.forwardsTo = []string{hostPort(c.inner)} })
	c.inner.set(func(s *testServer) { s.forwardsTo = []string{hostPort(c.target)} })
	// One hop as the app keeps one picked from its saved remotes, with its scheme; one as typed, without.
	mustSetRoute(t, p, c.target.locator(), record("null", c.outer.locator(), hop(c.inner)))

	roundTrip(t, mustOpen(t, p, c.target.locator()), c.target, "through two jump hosts")

	// Each host was logged in to once, and each hop opened one channel: to the next of the chain, and to the target.
	for _, s := range []*testServer{c.outer, c.inner, c.target} {
		if got := s.Handshakes(); got != 1 {
			t.Errorf("%s: handshakes = %d, want 1", hostPort(s), got)
		}
	}
	if got, want := c.outer.TcpForwards(), []string{hostPort(c.inner)}; !equalStrings(got, want) {
		t.Errorf("the outer hop forwarded to %q, want %q", got, want)
	}
	if got, want := c.inner.TcpForwards(), []string{hostPort(c.target)}; !equalStrings(got, want) {
		t.Errorf("the inner hop forwarded to %q, want %q", got, want)
	}
	if c.target.Forwards() != 1 {
		t.Errorf("the target's forwards to its server socket: %d, want 1", c.target.Forwards())
	}
	// Nothing asks a jump host for Rex: the probe runs on the target alone.
	if len(c.outer.Commands()) != 0 || len(c.inner.Commands()) != 0 || len(c.target.Commands()) == 0 {
		t.Errorf("commands: outer %q, inner %q, target %q", c.outer.Commands(), c.inner.Commands(), c.target.Commands())
	}

	// The connections are the pool's: a second stream logs in to nobody again, and rides the connection there.
	roundTrip(t, mustOpen(t, p, c.target.locator()), c.target, "once more")
	for _, s := range []*testServer{c.outer, c.inner, c.target} {
		if got := s.Handshakes(); got != 1 {
			t.Errorf("second stream: %s: handshakes = %d, want 1", hostPort(s), got)
		}
	}
	if got := c.inner.TcpForwards(); len(got) != 1 {
		t.Errorf("the inner hop forwarded %d times, want 1: the second stream rides the target's connection", len(got))
	}
	if got := c.target.Forwards(); got != 2 {
		t.Errorf("the target's forwards to its server socket: %d, want 2, one a stream", got)
	}
	// Forgetting the target drops its connection, which releases inner, which releases outer: every hop ends.
	p.Forget(c.target.locator())
	allEnded(t, c.outer, c.inner, c.target)
}

func TestAJumpHostRefusingTheChannelIsNamedAndTheTargetIsNotReached(t *testing.T) {
	const inner, outer = "the inner hop", "the outer hop"
	refuses := map[string]func(*chain){
		inner: func(c *chain) { c.inner.set(func(s *testServer) { s.refuseTcp = true }) },
		outer: func(c *chain) { c.outer.set(func(s *testServer) { s.refuseTcp = true }) },
	}
	for _, which := range []string{inner, outer} {
		t.Run(which, func(t *testing.T) {
			c := newChain(t)
			refuses[which](c)
			p := newTestPool(t, t.TempDir(), trusting())
			mustSetRoute(t, p, c.target.locator(), record("null", hop(c.outer), hop(c.inner)))

			_, err := p.Open(ctxFor(t, 10*time.Second), c.target.locator())
			e := asError(t, err)
			lost, through := targetOf(t, c.target), targetOf(t, c.inner)
			if which == outer {
				lost, through = targetOf(t, c.inner), targetOf(t, c.outer)
			}
			want := "Velo couldn't reach 127.0.0.1 on port " + strconv.Itoa(lost.Port) + " through the jump host " + hopName(through) + "."
			if e.Code != "unreachable" || e.Sentence != want {
				t.Fatalf("error = %+v, want unreachable %q", *e, want)
			}
			// No connection reached the target, nor the hop behind the one that refused.
			if c.target.Logins() != 0 {
				t.Errorf("the target took %d connections, want none", c.target.Logins())
			}
			if which == outer && c.inner.Logins() != 0 {
				t.Errorf("the inner hop took %d connections, want none", c.inner.Logins())
			}
		})
	}
}

func TestAJumpHostRefusingTheLoginIsNamedAndTheTargetIsNotReached(t *testing.T) {
	c := newChain(t)
	c.inner.set(func(s *testServer) { s.password = "seekrit" })
	a := &asker{fn: func(q Question) (string, bool) {
		switch q.Kind {
		case "hostkey":
			return "trust", true
		case "password":
			return "wrong", true
		}
		return "", false
	}}
	p := newTestPool(t, t.TempDir(), a)
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.outer), hop(c.inner)))

	_, err := p.Open(ctxFor(t, 20*time.Second), c.target.locator())
	e := asError(t, err)
	want := "Jump host rex@" + hopName(targetOf(t, c.inner)) + ": Password rejected for rex on 127.0.0.1."
	if e.Code != "password_refused" || e.Sentence != want {
		t.Fatalf("error = %+v, want password_refused %q", *e, want)
	}
	// The questions were the hops', each asked under its own login, and the target's was asked nothing.
	questions := a.questions()
	if len(questions) == 0 {
		t.Fatal("no question was asked")
	}
	for _, q := range questions {
		if q.Target != c.outer.locator() && q.Target != c.inner.locator() {
			t.Errorf("a question of %s: %+v", q.Target, q)
		}
	}
	if a.count("hostkey") != 2 || a.count("password") != maxSecretTries {
		t.Errorf("questions: %d hostkey and %d password, want 2 and %d", a.count("hostkey"), a.count("password"), maxSecretTries)
	}
	// No channel went to the target, so no connection reached it.
	if got := c.inner.TcpForwards(); len(got) != 0 {
		t.Errorf("the inner hop forwarded to %q, want nothing", got)
	}
	if c.target.Logins() != 0 {
		t.Errorf("the target took %d connections, want none", c.target.Logins())
	}
}

func TestACanceledJumpHostQuestionNamesTheHop(t *testing.T) {
	c := newChain(t)
	c.inner.set(func(s *testServer) { s.password = "seekrit" })
	a := &asker{fn: func(q Question) (string, bool) {
		if q.Kind == "hostkey" {
			return "trust", true
		}
		return answerCancel, false // the user's Cancel
	}}
	p := newTestPool(t, t.TempDir(), a)
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.inner)))

	_, err := p.Open(ctxFor(t, 10*time.Second), c.target.locator())
	e := asError(t, err)
	want := "Jump host rex@" + hopName(targetOf(t, c.inner)) + ": You canceled SSH sign-in to 127.0.0.1. Reconnect to sign in again."
	if e.Code != "declined" || e.Sentence != want {
		t.Fatalf("error = %+v, want declined %q", *e, want)
	}
	if c.target.Logins() != 0 {
		t.Errorf("the target took %d connections, want none", c.target.Logins())
	}
}

func TestAJumpHostNobodyAnswersIsNamed(t *testing.T) {
	target := newTestServer(t)
	target.install("rex")
	p := newTestPool(t, t.TempDir(), trusting())
	dead := deadServer(t)
	port := strings.TrimPrefix(dead, "ssh://rex@127.0.0.1:")
	mustSetRoute(t, p, target.locator(), record("null", strings.TrimPrefix(dead, "ssh://")))

	_, err := p.Open(ctxFor(t, 20*time.Second), target.locator())
	e := asError(t, err)
	want := "Jump host rex@127.0.0.1:" + port + ": Velo couldn't reach 127.0.0.1 on port " + port + "."
	if e.Code != "unreachable" || e.Sentence != want {
		t.Fatalf("error = %+v, want unreachable %q", *e, want)
	}
	if target.Logins() != 0 {
		t.Errorf("the target took %d connections, want none", target.Logins())
	}
}

func TestOneJumpHostReachesWhatTheDirectDialReaches(t *testing.T) {
	c := newChain(t)
	p := newTestPool(t, t.TempDir(), trusting())

	// By its own address.
	roundTrip(t, mustOpen(t, p, c.target.locator()), c.target, "direct")
	socket, _ := p.Remembered(c.target.locator())
	if c.inner.Handshakes() != 0 {
		t.Fatal("the inner hop took a login, want none")
	}
	p.Forget(c.target.locator())

	// Through one jump host: the same host, its server socket found as before, and a byte goes and comes back.
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.inner)))
	roundTrip(t, mustOpen(t, p, c.target.locator()), c.target, "through one jump host")
	if got, want := c.inner.TcpForwards(), []string{hostPort(c.target)}; !equalStrings(got, want) {
		t.Errorf("the inner hop forwarded to %q, want %q", got, want)
	}
	if got := c.target.Handshakes(); got != 2 {
		t.Errorf("the target's handshakes = %d, want 2 (one each way)", got)
	}
	if again, _ := p.Remembered(c.target.locator()); again.Socket != socket.Socket {
		t.Errorf("the server socket = %q through the jump host, %q by the direct dial", again.Socket, socket.Socket)
	}
}

func TestNoJumpHostDialsTheTargetByItsOwnAddress(t *testing.T) {
	c := newChain(t)
	var mu sync.Mutex
	var dials []string
	p := NewPool(t.TempDir(), func(ctx context.Context, network, addr string) (net.Conn, error) {
		mu.Lock()
		dials = append(dials, network+" "+addr)
		mu.Unlock()
		var d net.Dialer
		return d.DialContext(ctx, network, addr)
	}, trusting())
	t.Cleanup(p.CloseAll)
	// Another target's route is no business of this target's.
	mustSetRoute(t, p, c.inner.locator(), record("null", hop(c.outer)))

	for _, js := range []string{"", "{}", `{"jumps":[],"proxy":null}`, `{"jumps":null}`} {
		mustSetRoute(t, p, c.target.locator(), js)
		mu.Lock()
		dials = nil
		mu.Unlock()
		roundTrip(t, mustOpen(t, p, c.target.locator()), c.target, "by its own address")
		mu.Lock()
		got := append([]string(nil), dials...)
		mu.Unlock()
		// One TCP connection, to the target itself: the dial a target without a route always made.
		if want := []string{"tcp " + hostPort(c.target)}; !equalStrings(got, want) {
			t.Errorf("route %s: dials = %q, want %q", js, got, want)
		}
		if c.outer.Handshakes() != 0 || c.inner.Handshakes() != 0 {
			t.Errorf("route %s: a jump host was logged in to (outer %d, inner %d)", js, c.outer.Handshakes(), c.inner.Handshakes())
		}
		p.Forget(c.target.locator())
	}
}

func TestSetRouteReplacesClearsAndIsForOneLocator(t *testing.T) {
	c := newChain(t)
	second := newTestServer(t)
	second.install("rex")
	p := newTestPool(t, t.TempDir(), trusting())
	target := c.target.locator()
	outer, inner := targetOf(t, c.outer), targetOf(t, c.inner)

	mustSetRoute(t, p, target, record("null", hop(c.outer)))
	roundTrip(t, mustOpen(t, p, target), c.target, "through the outer hop")
	// Another target of the same host is reached by its own address: a route is its login's.
	roundTrip(t, mustOpen(t, p, second.locator()), second, "direct")
	if c.outer.Handshakes() != 1 || second.Logins() != 1 {
		t.Errorf("outer handshakes %d, the second target's connections %d; want 1 and 1 (a direct dial)", c.outer.Handshakes(), second.Logins())
	}

	// Replaced.
	p.Forget(target)
	mustSetRoute(t, p, target, record("null", hop(c.inner)))
	roundTrip(t, mustOpen(t, p, target), c.target, "through the inner hop")
	if got, want := c.inner.TcpForwards(), []string{hostPort(c.target)}; !equalStrings(got, want) {
		t.Errorf("after the replace the inner hop forwarded to %q, want %q", got, want)
	}
	if got, want := c.outer.TcpForwards(), []string{hostPort(c.target)}; !equalStrings(got, want) {
		t.Errorf("after the replace the outer hop forwarded to %q, want %q (nothing new)", got, want)
	}

	// What ParseTarget refuses, a hop that is the target itself, and text that is no record leave the route as it was.
	for _, bad := range []string{
		"not json", `[ "rex@gate" ]`, `{"jumps":"rex@gate"}`, `{"jumps":["rex@gate","-oProxyCommand=x@gate"]}`,
		`{"jumps":["rex@gate:0"]}`, `{"jumps":["rex@gate:70000"]}`, `{"jumps":["gate"]}`, `{"jumps":["rex@gate/path"]}`,
		`{"jumps":["rex:secret@gate"]}`, `{"jumps":["` + hop(c.target) + `"]}`, `{"jumps":["` + c.target.locator() + `"]}`,
	} {
		if err := p.SetRoute(target, bad); err == nil {
			t.Errorf("SetRoute(%s) took %s", target, bad)
		}
		if got, err := p.Jumps(target); err != nil || len(got) != 1 || got[0].String() != inner.String() {
			t.Errorf("after SetRoute(%s): jumps = %v (%v), want the inner hop's", bad, got, err)
		}
	}
	if err := p.SetRoute("ssh://-x@gate", record("null", hop(c.outer))); err == nil {
		t.Error("SetRoute took a malformed locator")
	}
	if got, _ := p.Jumps(second.locator()); len(got) != 0 {
		t.Errorf("the second target's jumps = %v, want none", got)
	}
	// The scheme and the host in another case name the same target (the user is as written).
	if err := p.SetRoute("SSH://rex@127.0.0.1:"+strconv.Itoa(c.target.port), record("null", hop(c.outer))); err != nil {
		t.Fatalf("SetRoute with the locator in another case: %v", err)
	}
	if got, _ := p.Jumps(target); len(got) != 1 || got[0].String() != outer.String() {
		t.Errorf("a locator in another case set another target's route: jumps = %v", got)
	}

	// Cleared.
	for _, js := range []string{"", `{"jumps":[],"proxy":null}`} {
		p.Forget(target)
		mustSetRoute(t, p, target, js)
		if got, _ := p.Jumps(target); len(got) != 0 {
			t.Errorf("route %s: jumps = %v, want none", js, got)
		}
		before := len(c.inner.TcpForwards())
		roundTrip(t, mustOpen(t, p, target), c.target, "by its own address")
		if got := c.inner.TcpForwards(); len(got) != before {
			t.Errorf("route %s: the inner hop forwarded to %q, want nothing new", js, got)
		}
	}
}

func TestAProxyInTheRecordIsNotReadYet(t *testing.T) {
	c := newChain(t)
	p := newTestPool(t, t.TempDir(), trusting())
	const proxy = `{"scheme":"socks5","host":"proxy.invalid","port":1080,"username":""}`
	const through = "through the jump host: nothing dials the proxy until #888"

	// Beside a jump host: the first connection is the jump host's own.
	mustSetRoute(t, p, c.target.locator(), record(proxy, hop(c.inner)))
	roundTrip(t, mustOpen(t, p, c.target.locator()), c.target, through)
	if got, want := c.inner.TcpForwards(), []string{hostPort(c.target)}; !equalStrings(got, want) {
		t.Errorf("the inner hop forwarded to %q, want %q", got, want)
	}
	// Alone: the target is reached by its own address.
	p.Forget(c.target.locator())
	mustSetRoute(t, p, c.target.locator(), record(proxy))
	if got, _ := p.Jumps(c.target.locator()); len(got) != 0 {
		t.Errorf("a proxy alone leaves jumps %v, want none", got)
	}
	before := len(c.inner.TcpForwards())
	roundTrip(t, mustOpen(t, p, c.target.locator()), c.target, through)
	if got := c.inner.TcpForwards(); len(got) != before {
		t.Errorf("a proxy alone had the inner hop forward to %q, want nothing new", got)
	}
}

func TestForgettingTheTargetMidChainDropsEveryHopItOpened(t *testing.T) {
	c := newChain(t)
	c.inner.set(func(s *testServer) { s.password = "seekrit" })
	asked := make(chan Question, 4)
	gone := make(chan struct{})
	a := &ctxAsker{fn: func(ctx context.Context, q Question) (string, bool) {
		switch q.Kind {
		case "hostkey":
			return "trust", true
		case "password":
			asked <- q
			<-ctx.Done() // the user never answers
			close(gone)
			return "", false
		}
		return "", false
	}}
	p := newTestPool(t, t.TempDir(), a)
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.outer), hop(c.inner)))

	errc := make(chan error, 1)
	go func() {
		_, err := p.Open(context.Background(), c.target.locator())
		errc <- err
	}()
	select {
	case q := <-asked:
		// The chain waits on the inner hop's login, over the outer hop's connection.
		if q.Target != c.inner.locator() {
			t.Fatalf("the question is %s's, want the inner hop's", q.Target)
		}
	case <-time.After(10 * time.Second):
		t.Fatal("the inner hop asked nothing")
	}
	if c.outer.Handshakes() != 1 || c.inner.Handshakes() != 0 || c.inner.Logins() != 1 {
		t.Fatalf("outer handshakes %d, inner handshakes %d and connections %d; want 1, 0 and 1", c.outer.Handshakes(), c.inner.Handshakes(), c.inner.Logins())
	}

	// The remote is disconnected while its chain waits.
	p.Forget(c.target.locator())
	select {
	case err := <-errc:
		if e := asError(t, err); e.Code != "closed_before_login" {
			t.Errorf("Open: %+v, want closed_before_login", *e)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("Open did not return once the target was forgotten")
	}
	// Both hops' connections ended, the one still logging in included; its question was taken back; no login and no
	// keepalive of the pool is left.
	waitFor(t, 5*time.Second, "the outer hop's connection to end", func() bool { return c.outer.Closed() == 1 })
	waitFor(t, 5*time.Second, "the inner hop's login to end", func() bool { return c.inner.Abandoned() == 1 })
	select {
	case <-gone:
	case <-time.After(5 * time.Second):
		t.Error("the inner hop's question still waits")
	}
	noPoolGoroutineLeft(t)
	if c.target.Logins() != 0 {
		t.Errorf("the target took %d connections, want none", c.target.Logins())
	}
}

func TestForgettingATargetReachedThroughJumpHostsDropsThem(t *testing.T) {
	c := newChain(t)
	p := newTestPool(t, t.TempDir(), trusting())
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.outer), hop(c.inner)))
	roundTrip(t, mustOpen(t, p, c.target.locator()), c.target, "through two jump hosts")

	p.Forget(c.target.locator())
	for _, s := range []*testServer{c.target, c.inner, c.outer} {
		waitFor(t, 5*time.Second, hostPort(s)+"'s connection to end", func() bool { return s.Closed() == 1 })
	}
	noPoolGoroutineLeft(t)
}

func TestAJumpHostAnotherTargetRidesOnStays(t *testing.T) {
	c := newChain(t)
	second := newTestServer(t)
	second.install("rex")
	c.inner.set(func(s *testServer) { s.forwardsTo = []string{hostPort(c.target), hostPort(second)} })
	p := newTestPool(t, t.TempDir(), trusting())
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.outer), hop(c.inner)))
	mustSetRoute(t, p, second.locator(), record("null", hop(c.inner)))

	roundTrip(t, mustOpen(t, p, c.target.locator()), c.target, "through both")
	roundTrip(t, mustOpen(t, p, second.locator()), second, "through the inner hop")
	// One connection to the inner hop, shared.
	if c.inner.Handshakes() != 1 || c.outer.Handshakes() != 1 {
		t.Fatalf("inner handshakes %d, outer %d; want 1 and 1", c.inner.Handshakes(), c.outer.Handshakes())
	}

	// The first remote is forgotten: the other remote still rides on the inner hop, and the inner hop's connection on
	// the outer one, so both stay, and the remote still reaches its target.
	p.Forget(c.target.locator())
	waitFor(t, 5*time.Second, "the target's connection to end", func() bool { return c.target.Closed() == 1 })
	roundTrip(t, mustOpen(t, p, second.locator()), second, "still through the inner hop")
	if c.inner.Closed() != 0 || c.outer.Closed() != 0 {
		t.Errorf("connections ended: inner %d, outer %d; want none: a remote rides on the inner hop", c.inner.Closed(), c.outer.Closed())
	}

	// The last one gone, they go too, each with the connection that rode on it.
	p.Forget(second.locator())
	waitFor(t, 5*time.Second, "the inner hop's connection to end", func() bool { return c.inner.Closed() == 1 })
	waitFor(t, 5*time.Second, "the outer hop's connection to end", func() bool { return c.outer.Closed() == 1 })
	noPoolGoroutineLeft(t)
}

func TestAJumpHostThatIsARemoteItselfKeepsItsConnection(t *testing.T) {
	c := newChain(t)
	p := newTestPool(t, t.TempDir(), trusting())
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.outer), hop(c.inner)))
	roundTrip(t, mustOpen(t, p, c.target.locator()), c.target, "through two jump hosts")

	// The inner hop is a remote of its own too: the same connection, and its Rex is asked for now.
	roundTrip(t, mustOpen(t, p, c.inner.locator()), c.inner, "the hop as a remote")
	if c.inner.Handshakes() != 1 || len(c.inner.Commands()) == 0 {
		t.Fatalf("inner handshakes %d, commands %q; want 1 and a probe", c.inner.Handshakes(), c.inner.Commands())
	}

	p.Forget(c.target.locator())
	waitFor(t, 5*time.Second, "the target's connection to end", func() bool { return c.target.Closed() == 1 })
	// Its remote keeps the inner hop's connection, and that rides on the outer hop's: both stay.
	if c.inner.Closed() != 0 || c.outer.Closed() != 0 {
		t.Errorf("connections ended: inner %d, outer %d; want none: the inner hop is a remote of its own", c.inner.Closed(), c.outer.Closed())
	}
	roundTrip(t, mustOpen(t, p, c.inner.locator()), c.inner, "the hop as a remote, still")
}

func TestAJumpHostSilentAtAChannelEndsTheChainInTime(t *testing.T) {
	c := newChain(t)
	c.inner.set(func(s *testServer) { s.ignoreOpens = true })
	p := newTestPool(t, t.TempDir(), trusting())
	p.channelTimeout = 300 * time.Millisecond
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.inner)))

	begin := time.Now()
	_, err := p.Open(ctxFor(t, 10*time.Second), c.target.locator())
	e := asError(t, err)
	want := "The jump host " + hopName(targetOf(t, c.inner)) + " didn't answer in time."
	if e.Code != "unreachable" || e.Sentence != want {
		t.Fatalf("error = %+v, want unreachable %q", *e, want)
	}
	if took := time.Since(begin); took > 3*time.Second {
		t.Errorf("the dial took %v, want the channel timeout and little more", took)
	}
	// The hop is dropped with the login that failed.
	waitFor(t, 5*time.Second, "the inner hop's connection to end", func() bool { return c.inner.Closed() == 1 })
	if c.target.Logins() != 0 {
		t.Errorf("the target took %d connections, want none", c.target.Logins())
	}
}

func TestACallerThatGivesUpMidChainLeavesTheLoginToGoOn(t *testing.T) {
	c := newChain(t)
	c.inner.set(func(s *testServer) { s.password = "seekrit" })
	asked, answer := make(chan Question, 4), make(chan struct{})
	a := &asker{fn: func(q Question) (string, bool) {
		switch q.Kind {
		case "hostkey":
			return "trust", true
		case "password":
			asked <- q
			<-answer
			return "seekrit", true
		}
		return "", false
	}}
	p := newTestPool(t, t.TempDir(), a)
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.inner)))

	ctx, cancel := context.WithTimeout(context.Background(), 300*time.Millisecond)
	defer cancel()
	_, err := p.Open(ctx, c.target.locator())
	if !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("Open: %v, want the caller's deadline", err)
	}
	select {
	case q := <-asked:
		if q.Target != c.inner.locator() {
			t.Fatalf("the question is %s's, want the inner hop's", q.Target)
		}
	case <-time.After(10 * time.Second):
		t.Fatal("the inner hop asked nothing")
	}
	// The question is still the pool's to have answered, and the chain goes on for the next Open.
	close(answer)
	roundTrip(t, mustOpen(t, p, c.target.locator()), c.target, "after the question")
	if got := a.count("password"); got != 1 {
		t.Errorf("password questions = %d, want 1: the login went on, nobody asked again", got)
	}
}

// Through a jump host that took its time (a question waited for the user), the target's own handshake keeps the
// whole connect timeout: the hops' time is not taken out of it.
func TestTheTargetsHandshakeKeepsItsWholeTimeAfterASlowHop(t *testing.T) {
	c := newChain(t)
	c.inner.set(func(s *testServer) { s.password = "seekrit" })
	c.target.set(func(s *testServer) { s.bannerDelay = 500 * time.Millisecond })
	a := &asker{fn: func(q Question) (string, bool) {
		switch q.Kind {
		case "hostkey":
			return "trust", true
		case "password":
			time.Sleep(800 * time.Millisecond) // the user takes a moment
			return "seekrit", true
		}
		return "", false
	}}
	p := newTestPool(t, t.TempDir(), a)
	p.connectTimeout, p.handshakeFloor = time.Second, 200*time.Millisecond
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.inner)))

	// Had the hop's 800 ms counted against the target, its handshake would have had the 200 ms floor, less than the
	// banner's 500 ms.
	roundTrip(t, mustOpen(t, p, c.target.locator()), c.target, "after a slow jump host")
}

// Two saved remotes, each the other's jump host, dial at once as the app's start dials its saved remotes: each chain
// dials its hop by its own address itself and joins nothing the other remote started, so neither waits for the other.
func TestTwoRemotesEachTheOthersJumpHostBothReachTheirs(t *testing.T) {
	c := newChain(t)
	p := newTestPool(t, t.TempDir(), trusting())
	mustSetRoute(t, p, c.outer.locator(), record("null", hop(c.inner)))
	mustSetRoute(t, p, c.inner.locator(), record("null", hop(c.outer)))

	type opened struct {
		s   *testServer
		c   net.Conn
		err error
	}
	results := make(chan opened, 2)
	for _, s := range []*testServer{c.outer, c.inner} {
		go func(s *testServer) {
			c, err := p.Open(context.Background(), s.locator())
			results <- opened{s, c, err}
		}(s)
	}
	var streams []net.Conn
	for range 2 {
		select {
		case got := <-results:
			if got.err != nil {
				t.Fatalf("Open(%s): %v", hostPort(got.s), got.err)
			}
			t.Cleanup(func() { got.c.Close() })
			streams = append(streams, got.c)
			roundTrip(t, got.c, got.s, "each through the other")
		case <-time.After(15 * time.Second):
			t.Fatal("a remote is still waiting for the other: each is the other's jump host")
		}
	}
	// However the two began (a remote whose hop is connected already by the other's chain uses that connection), each
	// host was dialed by its own address at most once, by whichever chain got there first: no chain went round the ring
	// and dialed it a second time.
	other := map[*testServer]*testServer{c.outer: c.inner, c.inner: c.outer}
	for s, via := range other {
		if byAddress := s.Logins() - len(via.TcpForwards()); byAddress > 1 || s.Logins() > 2 {
			t.Errorf("%s: %d connections, %d through %s; want at most one by its own address and two logins", hostPort(s), s.Logins(), len(via.TcpForwards()), hostPort(via))
		}
	}

	// Both remotes forgotten: every connection either host took ends, whoever rode on it (#887's review, P1).
	for _, s := range streams {
		s.Close()
	}
	p.Forget(c.outer.locator())
	p.Forget(c.inner.locator())
	allEnded(t, c.outer, c.inner)
}

// A chain joins a hop login another chain began, and waits for it no longer than a login step gets (stepTimeout). The
// outer hop's first connection is slow here: the second remote's chain gives up on joining it in time, and the first
// goes on to connect.
func TestAChainWaitingForAnotherRemotesHopLoginGivesUpAfterAStep(t *testing.T) {
	c := newChain(t)
	second := newTestServer(t)
	second.install("rex")
	p := newTestPool(t, t.TempDir(), trusting())
	p.connectTimeout, p.stepTimeout = 5*time.Second, 300*time.Millisecond
	var mu sync.Mutex
	slow := true
	var d net.Dialer
	p.dial = func(ctx context.Context, network, addr string) (net.Conn, error) {
		mu.Lock()
		wait := slow && addr == hostPort(c.outer)
		if wait {
			slow = false
		}
		mu.Unlock()
		if wait {
			time.Sleep(1500 * time.Millisecond)
		}
		return d.DialContext(ctx, network, addr)
	}
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.outer)))
	mustSetRoute(t, p, second.locator(), record("null", hop(c.outer)))

	first := make(chan error, 1)
	go func() {
		c, err := p.Open(context.Background(), c.target.locator())
		if err == nil {
			c.Close()
		}
		first <- err
	}()
	// Its own login, then the one its chain began to the hop.
	waitFor(t, 5*time.Second, "the first chain to begin the hop's login", func() bool { return goroutines("rexssh.(*Pool).runLogin") >= 2 })
	began := time.Now()
	_, err := p.Open(ctxFor(t, 10*time.Second), second.locator())
	e := asError(t, err)
	want := "The jump host " + hopName(targetOf(t, c.outer)) + " is still being connected to for another remote."
	if e.Code != "unreachable" || e.Sentence != want || e.Hop != targetOf(t, c.outer).String() {
		t.Fatalf("error = %+v, want unreachable %q at the hop", *e, want)
	}
	if took := time.Since(began); took >= 1200*time.Millisecond {
		t.Errorf("the second chain waited %v for the hop's login; want less than a step", took)
	}
	select {
	case err := <-first:
		if err != nil {
			t.Fatalf("the first remote: %v", err)
		}
	case <-time.After(10 * time.Second):
		t.Fatal("the first remote did not connect")
	}
}

// The chain starts at the last hop connected already: a hop before it that is out of reach is not dialed, and is
// asked for nothing.
func TestAChainStartsAtTheLastJumpHostConnectedAlready(t *testing.T) {
	c := newChain(t)
	dead := deadServer(t)
	deadHop := strings.TrimPrefix(dead, "ssh://")
	questions := 0
	a := &asker{fn: func(q Question) (string, bool) {
		if q.Target == dead {
			questions++ // asked of the hop out of reach
		}
		return "trust", q.Kind == "hostkey"
	}}
	dialed := map[string]bool{}
	var mu sync.Mutex
	var d net.Dialer
	p := NewPool(t.TempDir(), func(ctx context.Context, network, addr string) (net.Conn, error) {
		mu.Lock()
		dialed[addr] = true
		mu.Unlock()
		return d.DialContext(ctx, network, addr)
	}, a)
	t.Cleanup(p.CloseAll)
	roundTrip(t, mustOpen(t, p, c.inner.locator()), c.inner, "the inner hop as a remote")
	mustSetRoute(t, p, c.target.locator(), record("null", deadHop, hop(c.inner)))

	roundTrip(t, mustOpen(t, p, c.target.locator()), c.target, "from the hop connected already")
	mu.Lock()
	outOfReach := dialed[strings.TrimPrefix(dead, "rex@")]
	mu.Unlock()
	if outOfReach || questions != 0 {
		t.Errorf("the hop out of reach: dialed %v, questions %d; want neither", outOfReach, questions)
	}
	if c.inner.Handshakes() != 1 {
		t.Errorf("the inner hop took %d logins, want the one it had", c.inner.Handshakes())
	}
	if got, want := c.inner.TcpForwards(), []string{hostPort(c.target)}; !equalStrings(got, want) {
		t.Errorf("the inner hop forwarded to %q, want %q", got, want)
	}
}

// A connection is held as it is taken, and a rider that comes in late for a connection let go of earlier takes
// nothing of the one under its target's key now: a chain is never given a connection that is dropped under it, and
// never drops another chain's.
func TestAConnectionIsHeldAsItIsTakenAndALateRiderTakesOnlyItsOwn(t *testing.T) {
	c := newChain(t)
	p := newTestPool(t, t.TempDir(), trusting())
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.inner)))
	mustOpen(t, p, c.target.locator())
	roundTrip(t, mustOpen(t, p, c.inner.locator()), c.inner, "the hop as a remote")
	key := targetOf(t, c.inner).String()
	old := p.targets[key]

	// Held as it is taken: a chain takes the connection and lets go at once; the remote riding on it keeps it.
	first := p.takeLive(old)
	if first == nil {
		t.Fatal("no connection to take")
	}
	p.unride(first)
	if old.live() != first {
		t.Fatal("the connection was dropped while a remote rode on it")
	}

	// The hop's own remote is disconnected: the connection stays for the remote riding on it, and the target leaves the
	// pool.
	p.Forget(c.inner.locator())
	if !first.alive() {
		t.Fatal("the old connection closed when its remote was forgotten although a chain still rode on it")
	}
	// A later chain gets a hop of its own, and so a connection of its own.
	second := newTestServer(t)
	second.install("rex")
	mustSetRoute(t, p, second.locator(), record("null", hop(c.inner)))
	roundTrip(t, mustOpen(t, p, second.locator()), second, "through the hop of its own")
	fresh := p.targets[key]
	if fresh == old || fresh.live() == nil || fresh.live() == first {
		t.Fatal("the later chain did not get a hop of its own")
	}

	// The first remote is gone, and with it its ride on the old connection: a rider in late for it takes nothing of the
	// new one, and the old connection, left with nobody, closes.
	p.Forget(c.target.locator())
	waitFor(t, 5*time.Second, "the old connection to close once nobody rides on it", func() bool { return !first.alive() })
	if p.targets[key] != fresh || fresh.live() == nil {
		t.Error("a rider in late for the old connection took the new one")
	}
	waitFor(t, 5*time.Second, "the inner hop's old connection to have ended, and only it", func() bool { return c.inner.Closed() == 1 })
}

// Forgetting a remote that is a jump host of another leaves what rides on it: Disconnect closes that remote alone
// (#630). With its remote gone the hop is nobody's own: the last rider to end takes it.
func TestForgettingAJumpHostThatIsARemoteKeepsWhatRidesOnIt(t *testing.T) {
	c := newChain(t)
	p := newTestPool(t, t.TempDir(), trusting())
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.outer)))
	ride := mustOpen(t, p, c.target.locator())
	roundTrip(t, mustOpen(t, p, c.outer.locator()), c.outer, "the hop as a remote")

	p.Forget(c.outer.locator())
	roundTrip(t, ride, c.target, "still through the hop")
	if c.outer.Closed() != 0 {
		t.Errorf("the hop's connection ended %d times, want none: a remote rides on it", c.outer.Closed())
	}

	p.Forget(c.target.locator())
	waitFor(t, 5*time.Second, "the hop's connection to end once nothing rides on it", func() bool { return c.outer.Closed() == 1 })
	noPoolGoroutineLeft(t)
}

// A failure at a jump host carries the hop's login in its own field, "hop" in the JSON the core reads: the app acts
// on the hop with it, and reads no name out of the sentence. A failure of the target's own carries none.
func TestAFailureAtAJumpHostCarriesTheHopsLogin(t *testing.T) {
	c := newChain(t)
	c.inner.set(func(s *testServer) { s.password = "seekrit" })
	a := &asker{fn: func(q Question) (string, bool) {
		if q.Kind == "hostkey" {
			return "trust", true
		}
		return answerCancel, false
	}}
	p := newTestPool(t, t.TempDir(), a)
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.inner)))
	_, err := p.Open(ctxFor(t, 10*time.Second), c.target.locator())
	e := asError(t, err)
	inner := targetOf(t, c.inner).String()
	js, _ := json.Marshal(e)
	if e.Hop != inner || !strings.Contains(string(js), `"hop":"`+inner+`"`) {
		t.Fatalf("error = %+v, JSON %s; want the hop %q", *e, js, inner)
	}

	// A channel a hop refused carries the hop that was to open it.
	c.outer.set(func(s *testServer) { s.refuseTcp = true })
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.outer), hop(c.inner)))
	_, err = p.Open(ctxFor(t, 10*time.Second), c.target.locator())
	if e = asError(t, err); e.Hop != targetOf(t, c.outer).String() {
		t.Fatalf("error = %+v; want the hop that refused the channel", *e)
	}

	own := newTestServer(t)
	own.install("rex")
	own.set(func(s *testServer) { s.password = "seekrit" })
	_, err = newTestPool(t, t.TempDir(), a).Open(ctxFor(t, 10*time.Second), own.locator())
	if e = asError(t, err); e.Hop != "" {
		t.Fatalf("error = %+v; want no hop for the target's own failure", *e)
	}
}

// A route that names a jump host twice is a ring of its own: refused before anything is dialed, as malformed.
func TestARouteNamingAJumpHostTwiceIsMalformed(t *testing.T) {
	c := newChain(t)
	p := newTestPool(t, t.TempDir(), trusting())
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.outer), hop(c.inner), hop(c.outer)))

	_, err := p.Open(ctxFor(t, 10*time.Second), c.target.locator())
	e := asError(t, err)
	want := "Velo can't reach rex@" + hopName(targetOf(t, c.target)) + ": its route goes through the jump host rex@" + hopName(targetOf(t, c.outer)) + " twice."
	if e.Code != "malformed" || e.Sentence != want {
		t.Fatalf("error = %+v, want malformed %q", *e, want)
	}
	for _, s := range []*testServer{c.target, c.inner, c.outer} {
		if s.Logins() != 0 {
			t.Errorf("%s took %d connections, want none", hostPort(s), s.Logins())
		}
	}
}

// A chain never joins the login the hop's own remote began, which goes by the hop's own route: that one may be on its
// way through a slow host, and may name this chain's target back. The chain dials the hop by its own address itself.
func TestAChainDoesNotJoinTheHopOwnRemotesLogin(t *testing.T) {
	c := newChain(t)
	slow := newTestServer(t)
	slow.install("rex")
	slow.set(func(s *testServer) { s.bannerDelay = 3 * time.Second })
	p := newTestPool(t, t.TempDir(), trusting())
	p.connectTimeout, p.handshakeFloor = 10*time.Second, 6*time.Second
	mustSetRoute(t, p, c.inner.locator(), record("null", hop(slow)))
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.inner)))
	hopRemote := make(chan error, 1)
	go func() {
		c, err := p.Open(context.Background(), c.inner.locator())
		if err == nil {
			c.Close()
		}
		hopRemote <- err
	}()
	waitFor(t, 5*time.Second, "the hop's own remote to be under way through the slow host", func() bool { return slow.Logins() > 0 })

	began := time.Now()
	lab := mustOpen(t, p, c.target.locator())
	roundTrip(t, lab, c.target, "while the hop's own remote waits elsewhere")
	if took := time.Since(began); took > 1500*time.Millisecond {
		t.Errorf("the chain took %v: it waited for the hop's own remote's login", took)
	}
	// The hop was dialed by this chain alone so far: its own remote's login is still on its way through the slow host.
	if got := c.inner.Logins(); got != 1 {
		t.Errorf("the inner hop took %d connections, want the one this chain made", got)
	}
	select {
	case err := <-hopRemote:
		if err != nil {
			t.Fatalf("the hop's own remote: %v", err)
		}
	case <-time.After(15 * time.Second):
		t.Fatal("the hop's own remote did not connect")
	}

	// All three forgotten, every connection ends: the chain's to the hop by address, and the hop's own remote's by its route.
	lab.Close()
	p.Forget(c.target.locator())
	p.Forget(c.inner.locator())
	p.Forget(slow.locator())
	allEnded(t, c.target, c.inner, slow)
}

// A hop's login that waits out a turn-away pause is ended by the target being forgotten meanwhile: the channel the
// chain opened to that hop from the one before is closed with it, not left open on that hop's connection until the
// hop's sshd gives up on it.
func TestAStreamToAHopIsClosedWhenItsTargetIsForgottenInALoginsWait(t *testing.T) {
	c := newChain(t)
	p := newTestPool(t, t.TempDir(), trusting())
	p.turnAwayPause = 3 * time.Second
	// The outer hop is a remote of its own, so its connection outlives the chain: a channel left open on it would stay.
	roundTrip(t, mustOpen(t, p, c.outer.locator()), c.outer, "the outer hop as a remote")
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.outer), hop(c.inner)))
	// The inner hop turned a login away after a right password, and nobody holds it now: its next login, the chain's,
	// waits out the pause before it goes on, and ends when the chain lets go of the hop.
	hopT := targetOf(t, c.inner)
	inner := newTarget(hopT)
	inner.turnAways = turnAwayCount{n: 1, at: p.now()}
	p.mu.Lock()
	p.targets[inner.key] = inner
	p.mu.Unlock()

	stream := make(chan error, 1)
	go func() {
		c, err := p.Open(context.Background(), c.target.locator())
		if err == nil {
			c.Close()
		}
		stream <- err
	}()
	waitFor(t, 5*time.Second, "the channel to the inner hop", func() bool { return len(c.outer.TcpForwards()) == 1 })

	p.Forget(c.target.locator())
	if err := <-stream; err == nil {
		t.Fatal("the forgotten target connected")
	}
	// Closed from the hop before, the inner hop's connection to it ends before any handshake.
	waitFor(t, 2*time.Second, "the channel to the inner hop to close", func() bool { return c.inner.Abandoned() == 1 })
}

// allEnded fails unless every connection each server took has ended within 5 s, and the pool is left with no login or
// keepalive: what a chain or a remote's own login opened is nobody's once its remote is forgotten.
func allEnded(t *testing.T, servers ...*testServer) {
	t.Helper()
	for _, s := range servers {
		waitFor(t, 5*time.Second, hostPort(s)+"'s connections to end", func() bool { n := s.Logins(); return n > 0 && s.Closed()+s.Abandoned() == n })
	}
	noPoolGoroutineLeft(t)
}

// An unrouted jump host and a chain through it at startup share one login and one password question (#887's review,
// P1 scene 1): no duplicate login, no second prompt, and forgetting both ends every connection.
func TestAnUnroutedJumpHostAndAChainAtStartShareOneLogin(t *testing.T) {
	c := newChain(t)
	c.inner.set(func(s *testServer) { s.password = "seekrit" })
	var asked atomic.Int32
	a := &asker{fn: func(q Question) (string, bool) {
		switch q.Kind {
		case "hostkey":
			return "trust", true
		case "password":
			asked.Add(1)
			time.Sleep(300 * time.Millisecond) // slow to answer: the chain arrives while the remote's own login is under way
			return "seekrit", true
		}
		return "", false
	}}
	p := newTestPool(t, t.TempDir(), a)
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.inner)))

	hopRemote := make(chan error, 1)
	go func() {
		conn, err := p.Open(context.Background(), c.inner.locator())
		if err == nil {
			conn.Close()
		}
		hopRemote <- err
	}()
	waitFor(t, 5*time.Second, "the hop's own login to ask its password", func() bool { return asked.Load() == 1 })
	lab := mustOpen(t, p, c.target.locator())
	roundTrip(t, lab, c.target, "through the hop, sharing its own login")
	select {
	case err := <-hopRemote:
		if err != nil {
			t.Fatalf("the hop's own remote: %v", err)
		}
	case <-time.After(15 * time.Second):
		t.Fatal("the hop's own remote did not connect")
	}
	if got := c.inner.Logins(); got != 1 {
		t.Errorf("the unrouted hop took %d logins, want 1 shared login", got)
	}
	if got := asked.Load(); got != 1 {
		t.Errorf("the unrouted hop asked %d passwords, want 1", got)
	}

	lab.Close()
	p.Forget(c.target.locator())
	p.Forget(c.inner.locator())
	allEnded(t, c.inner, c.target)
}

// Two logins to one routed hop overlapping (#887's review, P1): the hop's own remote's (byRoute, finishing first as
// target.conn) and a chain's (byAddress, finishing second in target.others). Forgetting the hop's own remote closes
// its own un-ridden connection at once while the chain's connection stays for the chain, and forgetting both closes all.
func TestTwoLoginsToOneRoutedJumpHostAreBothHeldAndBothEndWithTheirRemotes(t *testing.T) {
	c := newChain(t)
	// The chain's direct login to inner pauses on bannerDelay while inner's own login through outer finishes first,
	// so inner's own connection becomes tg.conn and the chain's connection lands in tg.others.
	var n atomic.Int32
	gate := make(chan struct{})
	p := NewPool(t.TempDir(), func(ctx context.Context, network, addr string) (net.Conn, error) {
		if addr == hostPort(c.inner) && n.Add(1) == 1 {
			<-gate // hold the chain's direct TCP dial until inner's own login (via outer) finished
		}
		var d net.Dialer
		return d.DialContext(ctx, network, addr)
	}, trusting())
	t.Cleanup(p.CloseAll)
	mustSetRoute(t, p, c.inner.locator(), record("null", hop(c.outer)))
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.inner)))

	// Start the chain first so it enters loggedInAs(byAddress) and blocks in our dial before tg.conn exists.
	labDone := make(chan net.Conn, 1)
	labErr := make(chan error, 1)
	go func() {
		conn, err := p.Open(context.Background(), c.target.locator())
		if err != nil {
			labErr <- err
			return
		}
		labDone <- conn
	}()
	waitFor(t, 5*time.Second, "the chain to begin its byAddress login", func() bool { return n.Load() == 1 })

	// Now inner's own remote connects through outer and sets tg.conn (with 0 riders on it).
	roundTrip(t, mustOpen(t, p, c.inner.locator()), c.inner, "the hop's own remote via outer")
	close(gate)

	var lab net.Conn
	select {
	case err := <-labErr:
		t.Fatalf("the chain: %v", err)
	case lab = <-labDone:
	case <-time.After(15 * time.Second):
		t.Fatal("the chain did not connect")
	}
	roundTrip(t, lab, c.target, "through the chain's own connection in others")
	if got := c.inner.Logins(); got != 2 {
		t.Fatalf("the routed hop took %d connections, want 2: its remote's own and the chain's", got)
	}

	// Forgetting the hop's own remote closes its un-ridden own connection (and releases outer) while lab keeps working.
	p.Forget(c.inner.locator())
	waitFor(t, 5*time.Second, "the hop's own connection and outer to close", func() bool { return c.inner.Closed() == 1 && c.outer.Closed() == 1 })
	roundTrip(t, lab, c.target, "still works after the hop's own remote was forgotten")

	// Forgetting the chain's remote closes the chain's connection in others too.
	lab.Close()
	p.Forget(c.target.locator())
	allEnded(t, c.outer, c.inner, c.target)
}

// A chain joins no login the hop's own remote starts after a chain came through the hop either: how a login reaches
// the hop is written with the login that is under way and gone with it, so it does not pass for how the next one was
// started (#887's review, P2).
func TestAChainJoinsNoLoginTheHopsOwnRemoteStartsAfterAChainCameThroughIt(t *testing.T) {
	c := newChain(t)
	slow := newTestServer(t)
	slow.install("rex")
	slow.set(func(s *testServer) { s.password = "seekrit" })
	asked := make(chan struct{}, 4)
	a := &asker{fn: func(q Question) (string, bool) {
		switch q.Kind {
		case "hostkey":
			return "trust", true
		case "password":
			asked <- struct{}{}
			time.Sleep(3 * time.Second) // the person takes a while
			return "seekrit", true
		}
		return "", false
	}}
	p := newTestPool(t, t.TempDir(), a)
	p.connectTimeout, p.handshakeFloor = 10*time.Second, 6*time.Second
	mustSetRoute(t, p, c.inner.locator(), record("null", hop(slow)))
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.inner)))
	// The hop is a remote of its own, so its target stays from one chain to the next.
	gate := p.target(targetOf(t, c.inner))

	// A chain came through it before, and is gone; then the network changed, and the hop's connection with it.
	roundTrip(t, mustOpen(t, p, c.target.locator()), c.target, "through the hop once")
	p.Forget(c.target.locator())
	waitFor(t, 5*time.Second, "the hop to be left with no rider", func() bool {
		gate.mu.Lock()
		defer gate.mu.Unlock()
		return gate.conn != nil && gate.conn.riders == 0
	})
	gate.mu.Lock()
	old := gate.conn
	gate.mu.Unlock()
	old.close()
	waitFor(t, 5*time.Second, "the hop's connection to end", func() bool { return gate.live() == nil })

	// The hop's own remote dials first, by its route through the slow host, and waits there for the person.
	hopRemote := make(chan error, 1)
	go func() {
		c, err := p.Open(context.Background(), c.inner.locator())
		if err == nil {
			c.Close()
		}
		hopRemote <- err
	}()
	<-asked

	// The chain dials the hop by its own address itself, and connects while the person is still waited for elsewhere.
	before := c.inner.Logins()
	began := time.Now()
	roundTrip(t, mustOpen(t, p, c.target.locator()), c.target, "while the hop's own remote waits elsewhere")
	if took := time.Since(began); took > 1500*time.Millisecond {
		t.Errorf("the chain took %v: it joined the hop's own remote's login", took)
	}
	if got := c.inner.Logins(); got != before+1 {
		t.Errorf("the hop took %d connections, want the one this chain made until now", got-before)
	}
	select {
	case err := <-hopRemote:
		if err != nil {
			t.Fatalf("the hop's own remote: %v", err)
		}
	case <-time.After(15 * time.Second):
		t.Fatal("the hop's own remote did not connect")
	}
}

// Forgetting a remote that is a jump host ends its own login under way, with any hop of its own route and that hop's
// question, and leaves a chain's login to it alone (#887's review, P3). For an unrouted hop whose login a chain joined,
// forgetting the hop ends only the hop's Open while the shared login finishes for the chain.
func TestForgettingAJumpHostsOwnRemoteEndsItsOwnLoginAndNoChainLogin(t *testing.T) {
	c := newChain(t)
	slow := newTestServer(t)
	slow.install("rex")
	slow.set(func(s *testServer) { s.password = "slowpw" })
	c.inner.set(func(s *testServer) { s.password = "innerpw" })
	slowAsked := make(chan struct{}, 2)
	innerAsked := make(chan struct{}, 2)
	a := &ctxAsker{fn: func(ctx context.Context, q Question) (string, bool) {
		switch {
		case q.Kind == "hostkey":
			return "trust", true
		case q.Kind == "password" && q.Target == slow.locator():
			slowAsked <- struct{}{}
			<-ctx.Done() // waits until cancelled
			return "", false
		case q.Kind == "password" && q.Target == c.inner.locator():
			innerAsked <- struct{}{}
			time.Sleep(500 * time.Millisecond)
			return "innerpw", true
		}
		return "", false
	}}
	p := newTestPool(t, t.TempDir(), a)
	p.connectTimeout, p.handshakeFloor = 10*time.Second, 6*time.Second
	mustSetRoute(t, p, c.inner.locator(), record("null", hop(slow)))
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.inner)))
	open := func(s *testServer) chan error {
		done := make(chan error, 1)
		go func() {
			conn, err := p.Open(context.Background(), s.locator())
			if err == nil {
				conn.Close()
			}
			done <- err
		}()
		return done
	}
	// inner's own login waits for slow's password; target's chain waits for inner's password.
	own := open(c.inner)
	<-slowAsked
	chain := open(c.target)
	<-innerAsked

	// Forgetting inner ends inner's own login and cancels slow's login (and its password wait), while target's chain finishes.
	p.Forget(c.inner.locator())
	select {
	case err := <-own:
		if err == nil {
			t.Fatal("the forgotten remote's own login connected")
		}
	case <-time.After(10 * time.Second):
		t.Fatal("the forgotten remote's own login went on")
	}
	waitFor(t, 5*time.Second, "slow's login to end with the forgotten remote", func() bool { return slow.Abandoned() == 1 })
	select {
	case err := <-chain:
		if err != nil {
			t.Fatalf("the chain's login to the hop: %v", err)
		}
	case <-time.After(15 * time.Second):
		t.Fatal("the chain's login did not connect")
	}
	p.Forget(c.target.locator())
	allEnded(t, slow, c.inner, c.target)
}

// Forgetting an unrouted jump host while a chain shares its login ends the hop's own Open at once while the shared
// login finishes for the chain.
func TestForgettingAnUnroutedJumpHostEndsItsOpenWhileTheChainFinishes(t *testing.T) {
	c := newChain(t)
	c.inner.set(func(s *testServer) { s.password = "seekrit" })
	release := make(chan struct{})
	asked := make(chan struct{}, 2)
	a := &asker{fn: func(q Question) (string, bool) {
		switch q.Kind {
		case "hostkey":
			return "trust", true
		case "password":
			asked <- struct{}{}
			<-release
			return "seekrit", true
		}
		return "", false
	}}
	p := newTestPool(t, t.TempDir(), a)
	p.connectTimeout, p.handshakeFloor = 10*time.Second, 6*time.Second
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.inner)))

	own := make(chan error, 1)
	go func() {
		conn, err := p.Open(context.Background(), c.inner.locator())
		if err == nil {
			conn.Close()
		}
		own <- err
	}()
	<-asked
	chain := make(chan error, 1)
	go func() {
		conn, err := p.Open(context.Background(), c.target.locator())
		if err == nil {
			conn.Close()
		}
		chain <- err
	}()
	// Wait for the chain to join inner's login.
	innerKey := targetOf(t, c.inner).String()
	waitFor(t, 5*time.Second, "the chain to join the unrouted hop's login", func() bool {
		p.mu.Lock()
		tg := p.targets[innerKey]
		p.mu.Unlock()
		if tg == nil {
			return false
		}
		tg.mu.Lock()
		defer tg.mu.Unlock()
		return tg.login != nil && tg.login.chainWaiters == 1
	})

	p.Forget(c.inner.locator())
	select {
	case err := <-own:
		if err == nil {
			t.Fatal("the forgotten hop's Open connected")
		}
	case <-time.After(5 * time.Second):
		t.Fatal("the forgotten hop's Open did not end at once")
	}
	close(release)
	select {
	case err := <-chain:
		if err != nil {
			t.Fatalf("the chain did not finish on the shared login: %v", err)
		}
	case <-time.After(10 * time.Second):
		t.Fatal("the chain did not finish")
	}
	p.Forget(c.target.locator())
	allEnded(t, c.inner, c.target)
}

// CloseAll shuts even a forgotten target in p.left that holds an orphaned login no chain waits on any more (#887's
// review 3, P3): no target in p.targets points to it, so only p.left's sweep in CloseAll ends it.
func TestCloseAllShutsAForgottenHopsOrphanedLogin(t *testing.T) {
	c := newChain(t)
	second := newTestServer(t)
	second.install("rex")
	c.outer.set(func(s *testServer) { s.password = "seekrit" })
	asked := make(chan struct{}, 2)
	a := &ctxAsker{fn: func(ctx context.Context, q Question) (string, bool) {
		switch q.Kind {
		case "hostkey":
			return "trust", true
		case "password":
			asked <- struct{}{}
			<-ctx.Done()
			return "", false
		}
		return "", false
	}}
	p := newTestPool(t, t.TempDir(), a)
	p.stepTimeout = 200 * time.Millisecond
	mustSetRoute(t, p, c.target.locator(), record("null", hop(c.outer)))
	mustSetRoute(t, p, second.locator(), record("null", hop(c.outer)))
	// Lab1 starts outer's hop login (byAddress, ownLogin == nil); Lab2 joins it (chainWaiters == 2, stepTimeout).
	lab1 := make(chan error, 1)
	go func() {
		conn, err := p.Open(context.Background(), c.target.locator())
		if err == nil {
			conn.Close()
		}
		lab1 <- err
	}()
	<-asked
	lab2 := make(chan error, 1)
	go func() {
		conn, err := p.Open(context.Background(), second.locator())
		if err == nil {
			conn.Close()
		}
		lab2 <- err
	}()
	outerKey := targetOf(t, c.outer).String()
	waitFor(t, 5*time.Second, "second chain to join outer's login", func() bool {
		p.mu.Lock()
		tg := p.targets[outerKey]
		p.mu.Unlock()
		if tg == nil {
			return false
		}
		tg.mu.Lock()
		defer tg.mu.Unlock()
		return tg.login != nil && tg.login.chainWaiters == 2
	})
	// Forget Lab1 while Lab2 still waits -> outer's login stays (chainWaiters == 1). Then Lab2 hits stepTimeout ->
	// outer's login is left running with chainWaiters == 0. Forget(outer) detaches outer into p.left.
	p.Forget(c.target.locator())
	<-lab1
	if err := <-lab2; err == nil {
		t.Fatal("Lab2 connected without an answer")
	}
	p.Forget(c.outer.locator())
	if c.outer.Abandoned() != 0 {
		t.Fatal("outer's orphaned login already ended before CloseAll")
	}
	// Nothing in p.targets rides on outer any more: only CloseAll's sweep of p.left ends it.
	p.CloseAll()
	waitFor(t, 5*time.Second, "CloseAll to shut the forgotten target in p.left", func() bool { return c.outer.Abandoned() == 1 })
	noPoolGoroutineLeft(t)
}

// If the jump host a chain chose to start at ends before the chain takes it (#887's review, P3), the chain restarts
// from the first hop instead of dialing that later hop directly by its own address.
func TestAChainRestartsFromTheFirstHopWhenItsChosenStartEnded(t *testing.T) {
	c := newChain(t)
	var dialedInner atomic.Bool
	p := NewPool(t.TempDir(), func(ctx context.Context, network, addr string) (net.Conn, error) {
		if addr == hostPort(c.inner) {
			dialedInner.Store(true)
			return nil, errors.New("inner is private: must not be dialed directly")
		}
		var d net.Dialer
		return d.DialContext(ctx, network, addr)
	}, trusting())
	t.Cleanup(p.CloseAll)
	tg := p.target(targetOf(t, c.target))
	jumps := []Target{targetOf(t, c.outer), targetOf(t, c.inner)}

	// start = 1 as if hopLive saw inner alive, and inner ended before takeLive: must restart at 0 (outer -> inner).
	stream, rides, err := p.chainFrom(tg.ctx, tg, jumps, 1)
	if err != nil {
		t.Fatalf("chainFrom: %v", err)
	}
	stream.Close()
	p.letGo(rides)
	if dialedInner.Load() {
		t.Fatal("inner was dialed directly instead of through outer")
	}
	if got, want := c.outer.TcpForwards(), []string{hostPort(c.inner)}; !equalStrings(got, want) {
		t.Errorf("outer forwarded to %q, want %q", got, want)
	}
	if got, want := c.inner.TcpForwards(), []string{hostPort(c.target)}; !equalStrings(got, want) {
		t.Errorf("inner forwarded to %q, want %q", got, want)
	}
	p.Forget(c.target.locator())
	allEnded(t, c.outer, c.inner)
}

// Forgetting a remote ends its own login even when the dial that started it already timed out and nobody is waiting
// in waitOwnLogin any more (#887's review, P3).
func TestForgettingARemoteEndsItsOwnLoginAfterItsDialTimedOut(t *testing.T) {
	c := newChain(t)
	slow := newTestServer(t)
	slow.install("rex")
	slow.set(func(s *testServer) { s.password = "slowpw" })
	asked := make(chan struct{}, 2)
	a := &ctxAsker{fn: func(ctx context.Context, q Question) (string, bool) {
		switch q.Kind {
		case "hostkey":
			return "trust", true
		case "password":
			asked <- struct{}{}
			<-ctx.Done()
			return "", false
		}
		return "", false
	}}
	p := newTestPool(t, t.TempDir(), a)
	p.connectTimeout, p.handshakeFloor = 10*time.Second, 6*time.Second
	mustSetRoute(t, p, c.inner.locator(), record("null", hop(slow)))

	dctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() {
		conn, err := p.Open(dctx, c.inner.locator())
		if err == nil {
			conn.Close()
		}
		done <- err
	}()
	<-asked
	cancel() // caller dial gives up: login stays going for the core's next try
	if err := <-done; err == nil {
		t.Fatal("cancelled dial connected")
	}
	if slow.Abandoned() != 0 {
		t.Fatalf("slow's login ended on a caller dial timeout alone")
	}

	// Forget ends the orphaned ownLogin and cancels slow's wait.
	p.Forget(c.inner.locator())
	waitFor(t, 5*time.Second, "slow's login to end on Forget", func() bool { return slow.Abandoned() == 1 })
	noPoolGoroutineLeft(t)
}

// A forgotten unrouted jump host whose login still has a chain waiting stays in p.targets so that if the chain hits
// stepTimeout, its retry rejoins the same login and asks the password once (#887's review 3, P2), and the connection
// closes once nobody rides it.
func TestARetryAfterStepTimeoutRejoinsAForgottenHopsSharedLogin(t *testing.T) {
	t.Run("retry rejoins and connects with one login and one question", func(t *testing.T) {
		c := newChain(t)
		c.inner.set(func(s *testServer) { s.password = "seekrit" })
		var askedCount atomic.Int32
		asked := make(chan struct{}, 4)
		release := make(chan struct{})
		a := &ctxAsker{fn: func(ctx context.Context, q Question) (string, bool) {
			switch q.Kind {
			case "hostkey":
				return "trust", true
			case "password":
				askedCount.Add(1)
				asked <- struct{}{}
				select {
				case <-release:
					return "seekrit", true
				case <-ctx.Done():
					return "", false
				}
			}
			return "", false
		}}
		p := newTestPool(t, t.TempDir(), a)
		p.stepTimeout = 250 * time.Millisecond
		p.connectTimeout, p.handshakeFloor = 10*time.Second, 6*time.Second
		mustSetRoute(t, p, c.target.locator(), record("null", hop(c.inner)))

		// Bastion opens first; Lab joins its byAddress login.
		bastionErr := make(chan error, 1)
		go func() {
			conn, err := p.Open(context.Background(), c.inner.locator())
			if err == nil {
				conn.Close()
			}
			bastionErr <- err
		}()
		<-asked
		lab1Err := make(chan error, 1)
		go func() {
			conn, err := p.Open(context.Background(), c.target.locator())
			if err == nil {
				conn.Close()
			}
			lab1Err <- err
		}()
		innerKey := targetOf(t, c.inner).String()
		waitFor(t, 5*time.Second, "Lab to join Bastion's login", func() bool {
			p.mu.Lock()
			tg := p.targets[innerKey]
			p.mu.Unlock()
			if tg == nil {
				return false
			}
			tg.mu.Lock()
			defer tg.mu.Unlock()
			return tg.login != nil && tg.login.chainWaiters == 1
		})

		// Forget Bastion while Lab waits: Bastion's Open ends at once; Lab's first try hits stepTimeout.
		p.Forget(c.inner.locator())
		if err := <-bastionErr; err == nil {
			t.Fatal("forgotten Bastion connected")
		}
		if e := asError(t, <-lab1Err); e.Code != "unreachable" || e.Hop != innerKey {
			t.Fatalf("first Lab try = %+v, want unreachable at %s", *e, innerKey)
		}

		// Lab retries: must rejoin the same login on the same target, not open a second login or ask a second password.
		lab2 := make(chan net.Conn, 1)
		lab2Err := make(chan error, 1)
		go func() {
			conn, err := p.Open(context.Background(), c.target.locator())
			if err != nil {
				lab2Err <- err
				return
			}
			lab2 <- conn
		}()
		waitFor(t, 5*time.Second, "Lab's retry to rejoin the same login", func() bool {
			p.mu.Lock()
			tg := p.targets[innerKey]
			p.mu.Unlock()
			if tg == nil {
				return false
			}
			tg.mu.Lock()
			defer tg.mu.Unlock()
			return tg.login != nil && tg.login.chainWaiters == 1
		})

		// Answer after the first try's deadline: Lab connects through the single login, asked once.
		close(release)
		var conn net.Conn
		select {
		case err := <-lab2Err:
			t.Fatalf("Lab retry failed: %v", err)
		case conn = <-lab2:
		case <-time.After(10 * time.Second):
			t.Fatal("Lab retry did not connect")
		}
		roundTrip(t, conn, c.target, "through the rejoined shared login")
		if got := c.inner.Logins(); got != 1 {
			t.Errorf("Bastion took %d logins, want 1", got)
		}
		if got := askedCount.Load(); got != 1 {
			t.Errorf("Bastion asked %d passwords, want 1", got)
		}

		// Once nobody rides it, the connection closes.
		conn.Close()
		p.Forget(c.target.locator())
		allEnded(t, c.inner, c.target)
	})

	t.Run("answer after deadline with nobody riding closes the connection", func(t *testing.T) {
		c := newChain(t)
		c.inner.set(func(s *testServer) { s.password = "seekrit" })
		asked := make(chan struct{}, 2)
		release := make(chan struct{})
		a := &ctxAsker{fn: func(ctx context.Context, q Question) (string, bool) {
			switch q.Kind {
			case "hostkey":
				return "trust", true
			case "password":
				asked <- struct{}{}
				<-release
				return "seekrit", true
			}
			return "", false
		}}
		p := newTestPool(t, t.TempDir(), a)
		p.stepTimeout = 200 * time.Millisecond
		mustSetRoute(t, p, c.target.locator(), record("null", hop(c.inner)))

		bastionErr := make(chan error, 1)
		go func() {
			conn, err := p.Open(context.Background(), c.inner.locator())
			if err == nil {
				conn.Close()
			}
			bastionErr <- err
		}()
		<-asked
		labErr := make(chan error, 1)
		go func() {
			conn, err := p.Open(context.Background(), c.target.locator())
			if err == nil {
				conn.Close()
			}
			labErr <- err
		}()
		innerKey := targetOf(t, c.inner).String()
		waitFor(t, 5*time.Second, "Lab to join", func() bool {
			p.mu.Lock()
			tg := p.targets[innerKey]
			p.mu.Unlock()
			if tg == nil {
				return false
			}
			tg.mu.Lock()
			defer tg.mu.Unlock()
			return tg.login != nil && tg.login.chainWaiters == 1
		})
		p.Forget(c.inner.locator())
		<-bastionErr
		<-labErr // stepTimeout expired; nobody retries
		close(release)
		allEnded(t, c.inner)
	})
}

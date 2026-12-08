package rexssh

import (
	"context"
	"errors"
	"net"
	"slices"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"golang.org/x/crypto/ssh"
)

// movedClock is the pool's clock in a test's hands (#786): now, and afterFunc, whose timers
// fire when advance takes the clock past them, the earliest first, each on a goroutine of its
// own as time.AfterFunc runs them. A timer stopped before then never fires.
type movedClock struct {
	mu    sync.Mutex
	at    time.Time
	tasks []*movedTimer
}

// movedTimer is one a movedClock armed.
type movedTimer struct {
	deadline time.Time
	f        func()
	mu       sync.Mutex
	stopped  bool
	fired    bool
}

func newMovedClock() *movedClock { return &movedClock{at: time.Unix(1_700_000_000, 0)} }

// take gives the clock to the pool: the login's watchdog runs on it from here.
func (c *movedClock) take(p *Pool) {
	p.now, p.afterFunc = c.now, c.afterFunc
}

func (c *movedClock) now() time.Time {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.at
}

func (c *movedClock) afterFunc(d time.Duration, f func()) timer {
	c.mu.Lock()
	defer c.mu.Unlock()
	t := &movedTimer{deadline: c.at.Add(d), f: f}
	c.tasks = append(c.tasks, t)
	return t
}

// left is how long the earliest timer still armed has; 0 when none is.
func (c *movedClock) left() time.Duration {
	c.mu.Lock()
	defer c.mu.Unlock()
	var left time.Duration
	for _, t := range c.tasks {
		if l := t.deadline.Sub(c.at); t.armed() && (left == 0 || l < left) {
			left = l
		}
	}
	return left
}

// advance moves the clock by d and fires the timers that fell due.
func (c *movedClock) advance(d time.Duration) {
	c.mu.Lock()
	c.at = c.at.Add(d)
	var due, kept []*movedTimer
	for _, t := range c.tasks {
		if t.armed() && !t.deadline.After(c.at) {
			due = append(due, t)
		} else {
			kept = append(kept, t)
		}
	}
	c.tasks = kept
	c.mu.Unlock()
	slices.SortFunc(due, func(a, b *movedTimer) int { return a.deadline.Compare(b.deadline) })
	for _, t := range due {
		t.fire()
	}
}

// armed: not stopped, and not run.
func (t *movedTimer) armed() bool {
	t.mu.Lock()
	defer t.mu.Unlock()
	return !t.stopped && !t.fired
}

func (t *movedTimer) Stop() bool {
	t.mu.Lock()
	defer t.mu.Unlock()
	if !t.armedLocked() {
		return false
	}
	t.stopped = true
	return true
}

// fire runs the timer once, unless it was stopped.
func (t *movedTimer) fire() {
	t.mu.Lock()
	defer t.mu.Unlock()
	if !t.armedLocked() {
		return
	}
	t.fired = true
	go t.f()
}

func (t *movedTimer) armedLocked() bool { return !t.stopped && !t.fired }

// heldHost is a host that logs in with the answer to one question, and holds the reply to
// its first answer until letAnswer: a Duo push or an approval that waits for the person.
// answered counts the answers that reached it.
type heldHost struct {
	srv      *testServer
	release  chan struct{}
	once     sync.Once
	answered atomic.Int32
}

func newHeldHost(t *testing.T, set func(s *testServer)) *heldHost {
	t.Helper()
	h := &heldHost{srv: newTestServer(t), release: make(chan struct{})}
	h.srv.install("rex")
	h.srv.set(set)
	h.srv.set(func(s *testServer) {
		s.onAnswer = func() {
			if h.answered.Add(1) == 1 {
				<-h.release
			}
		}
	})
	t.Cleanup(h.letAnswer)
	return h
}

func (h *heldHost) letAnswer() { h.once.Do(func() { close(h.release) }) }

func (h *heldHost) waitForAnswer(t *testing.T, n int32) {
	t.Helper()
	waitFor(t, 5*time.Second, "an answer to reach the host", func() bool { return h.answered.Load() >= n })
}

// answering trusts the host key and gives answer to the question.
func answering(answer string) *asker {
	return &asker{fn: func(q Question) (string, bool) {
		if q.Kind == "hostkey" {
			return "trust", true
		}
		return answer, true
	}}
}

// openApart opens p's stream to loc on a goroutine of its own: stream is where it lands,
// done gets how the Open ended.
func openApart(p *Pool, ctx context.Context, loc string) (stream *net.Conn, done <-chan error) {
	var c net.Conn
	ch := make(chan error, 1)
	go func() {
		conn, err := p.Open(ctx, loc)
		c = conn
		ch <- err
	}()
	return &c, ch
}

// stillWaiting fails when the Open that reports on done ended before its time.
func stillWaiting(t *testing.T, what string, done <-chan error) {
	t.Helper()
	select {
	case err := <-done:
		t.Fatalf("%s: the login ended already: %v", what, err)
	case <-time.After(300 * time.Millisecond):
	}
}

// #786: once a login has asked a question it waits afterQuestionTimeout for the host, where
// it waited loginStepTimeout: a Duo push or a Tailscale SSH approval that takes a while still
// logs in. A host that says nothing for the whole wait ends the login as answer_stalled, which
// the core does not try again: the pool opens no second login for the target by itself, and
// the login a Reconnect opens asks with AfterStall. On the pool's clock, which the test moves.
func TestALoginWithAQuestionWaitsFiveMinutesForTheHost(t *testing.T) {
	const sentence = "127.0.0.1 didn't answer for 5 minutes during SSH sign-in for rex. Reconnect to try again."
	for _, tc := range []struct {
		name         string
		set          func(s *testServer)
		kind, answer string
	}{
		{"password", func(s *testServer) { s.password = "pw" }, "password", "pw"},
		{"prompt", func(s *testServer) {
			s.kbd = []kbdQuestion{{text: "Verification code: ", want: "123456", echo: true}}
		}, "prompt", "123456"},
	} {
		// The host answers four minutes in (a push approved then): the login waits, and works.
		h := newHeldHost(t, tc.set)
		p := newTestPool(t, "", answering(tc.answer))
		clock := newMovedClock()
		clock.take(p)
		loc := h.srv.locator()
		stream, done := openApart(p, ctxFor(t, 10*time.Second), loc)
		h.waitForAnswer(t, 1)
		if left := clock.left(); left != afterQuestionTimeout {
			t.Fatalf("%s: the login waits %v for the host after the question, want %v", tc.name, left, afterQuestionTimeout)
		}
		clock.advance(4 * time.Minute)
		h.letAnswer()
		if err := <-done; err != nil {
			t.Fatalf("%s: a reply after four minutes: %v", tc.name, err)
		}
		t.Cleanup(func() { (*stream).Close() })
		roundTrip(t, *stream, h.srv, tc.name+": a push approved after four minutes")

		// No reply: the login waits the whole five minutes, then gives up. (Another host: the
		// first answered its one held answer.)
		h = newHeldHost(t, tc.set)
		a := answering(tc.answer)
		p = newTestPool(t, "", a)
		clock = newMovedClock()
		clock.take(p)
		loc = h.srv.locator()
		_, done = openApart(p, ctxFor(t, 10*time.Second), loc)
		h.waitForAnswer(t, 1)
		clock.advance(afterQuestionTimeout - time.Second)
		if left := clock.left(); left != time.Second {
			t.Fatalf("%s: a second before its five minutes, the login waits %v more", tc.name, left)
		}
		stillWaiting(t, tc.name+", a second before its five minutes", done)
		clock.advance(time.Second)
		err := <-done
		h.letAnswer()
		if e := asError(t, err); e.Code != "answer_stalled" || e.Sentence != sentence || e.Fix != "" {
			t.Fatalf("%s: a login that gave up: %+v\nwant answer_stalled %q", tc.name, e, sentence)
		}
		// The one Open made the one login, and none is left under way: the pool dials the
		// target again only for a caller, as a Reconnect is.
		if n := h.srv.Logins(); n != 1 {
			t.Errorf("%s: the pool opened %d connections for the target, want the one login", tc.name, n)
		}
		target, perr := ParseTarget(loc)
		if perr != nil {
			t.Fatal(perr)
		}
		tg := p.target(target)
		tg.mu.Lock()
		login, conn := tg.login, tg.conn
		tg.mu.Unlock()
		if login != nil || conn != nil {
			t.Errorf("%s: a login or a connection is left under way for the target", tc.name)
		}
		// Reconnect: the login the user opens asks with AfterStall, so no saved answer goes out.
		roundTrip(t, mustOpen(t, p, loc), h.srv, tc.name+": after Reconnect")
		if n := h.srv.Logins(); n != 2 {
			t.Errorf("%s: %d connections after Reconnect, want the Reconnect's own", tc.name, n)
		}
		retry, marks := marksOf(a.questions())
		if !slices.Equal(marks, []bool{false, true}) || slices.Contains(retry, true) {
			t.Errorf("%s: AfterStall of the two logins' questions = %v (Retry %v), want [false true]", tc.name, marks, retry)
		}
	}
}

// #786: the wait after a question is not for the key stage. The keys go out and nothing is
// asked until the host has answered them, so that wait keeps loginStepTimeout, 45 s: a host
// that says nothing there ends the login as closed_before_login, as before. A host that says
// nothing after its host key is no hold either (review of round 1: that is a network that went
// away, and the person has answered nothing): the rest of the key exchange and the first method
// wait 45 s too, not afterQuestionTimeout.
func TestTheKeyStageKeepsItsStepTimeout(t *testing.T) {
	srv := newTestServer(t)
	srv.install("rex")
	pems, _, _ := newKeys(t, 2)
	entered, hold := make(chan struct{}), make(chan struct{})
	var once sync.Once
	release := sync.OnceFunc(func() { close(hold) })
	defer release()
	srv.set(func(s *testServer) {
		s.configureAuth = func(cfg *ssh.ServerConfig) {
			cfg.NoClientAuth = false
			cfg.PublicKeyCallback = func(ssh.ConnMetadata, ssh.PublicKey) (*ssh.Permissions, error) {
				once.Do(func() { close(entered) }) // the host has the keys, and says nothing
				<-hold
				return nil, errors.New("held")
			}
		}
	})
	p := newTestPool(t, "", trusting())
	if err := p.SetIdentities(pems); err != nil {
		t.Fatal(err)
	}
	clock := newMovedClock()
	clock.take(p)
	_, done := openApart(p, ctxFor(t, 10*time.Second), srv.locator())
	select {
	case <-entered:
	case <-time.After(5 * time.Second):
		t.Fatal("the keys never reached the host")
	}
	if left := clock.left(); left != loginStepTimeout {
		t.Fatalf("the key stage waits %v for the host, want %v", left, loginStepTimeout)
	}
	clock.advance(loginStepTimeout - time.Second)
	stillWaiting(t, "a second before the key stage's wait ends", done)
	clock.advance(time.Second)
	release()
	if e := asError(t, <-done); e.Code != "closed_before_login" {
		t.Fatalf("a key stage the host never answered: %+v, want closed_before_login", e)
	}
	if n := srv.Logins(); n != 1 {
		t.Errorf("the pool opened %d connections, want the one login", n)
	}

	// The host key question: the phone answers from its store, and the host's "none" attempt
	// then waits without a word, as a network that went away after the key exchange does.
	quiet, holdRest := make(chan struct{}), make(chan struct{})
	releaseRest := sync.OnceFunc(func() { close(holdRest) })
	defer releaseRest()
	var quietOnce sync.Once
	srv = newTestServer(t)
	srv.install("rex")
	srv.set(func(s *testServer) {
		s.configureAuth = func(cfg *ssh.ServerConfig) {
			cfg.NoClientAuthCallback = func(ssh.ConnMetadata) (*ssh.Permissions, error) {
				quietOnce.Do(func() { close(quiet) }) // the key was answered: the rest says nothing
				<-holdRest
				return nil, errors.New("held")
			}
		}
	})
	p = newTestPool(t, "", trusting())
	clock = newMovedClock()
	clock.take(p)
	_, done = openApart(p, ctxFor(t, 10*time.Second), srv.locator())
	select {
	case <-quiet:
	case err := <-done:
		t.Fatalf("the login ended before the host key was answered: %v", err)
	case <-time.After(5 * time.Second):
		t.Fatal("the login never got past the host key")
	}
	if left := clock.left(); left != loginStepTimeout {
		t.Fatalf("a host that says nothing after its key is waited for %v, want %v", left, loginStepTimeout)
	}
	clock.advance(loginStepTimeout - time.Second)
	stillWaiting(t, "a second before the wait after the host key ends", done)
	clock.advance(time.Second)
	releaseRest()
	if e := asError(t, <-done); e.Code != "closed_before_login" {
		t.Fatalf("a host that says nothing after its key: %+v, want closed_before_login", e)
	}
	if n := srv.Logins(); n != 1 {
		t.Errorf("the pool opened %d connections, want the one login", n)
	}
}

// #786, review of round 1, P1-1: the method after the keys is another wait. pam_duo's push
// goes out in the first keyboard-interactive round, which sends nothing again until the person
// approves, and that round comes after the key stage's 45 s. So it gets the wait after a
// question, 5 minutes: an approval that takes a while still logs in, and one that never comes
// ends as answer_stalled (another login would push again), not as a stall the core retries
// into a second push.
func TestThePushAfterTheKeysWaitsFiveMinutes(t *testing.T) {
	const sentence = "127.0.0.1 didn't answer for 5 minutes during SSH sign-in for rex. Reconnect to try again."
	answer := &asker{fn: func(q Question) (string, bool) {
		if q.Kind == "hostkey" {
			return "trust", true
		}
		return "1", true // the code, once the push is approved
	}}
	pems, _, _ := newKeys(t, 1)
	pemKey := pems[0]

	// Approved four minutes in: the round's answer goes out, and the login works.
	srv := newTestServer(t)
	srv.install("rex")
	entered, hold := make(chan struct{}), make(chan struct{})
	closePush := sync.OnceFunc(func() { close(hold) })
	defer closePush()
	var rounds atomic.Int32
	var once sync.Once
	srv.set(func(s *testServer) {
		s.configureAuth = func(cfg *ssh.ServerConfig) {
			cfg.NoClientAuth = false
			cfg.PublicKeyCallback = func(ssh.ConnMetadata, ssh.PublicKey) (*ssh.Permissions, error) {
				return nil, &ssh.PartialSuccessError{Next: ssh.ServerAuthCallbacks{KeyboardInteractiveCallback: func(_ ssh.ConnMetadata, ask ssh.KeyboardInteractiveChallenge) (*ssh.Permissions, error) {
					rounds.Add(1)
					once.Do(func() { close(entered) }) // the push starts, and nothing comes until it is approved
					<-hold
					if _, err := ask("", "", []string{"Passcode or option (1-1): "}, []bool{true}); err != nil {
						return nil, err
					}
					return nil, nil
				}}}
			}
		}
	})
	p := newTestPool(t, "", answer)
	if err := p.SetIdentities([][]byte{pemKey}); err != nil {
		t.Fatal(err)
	}
	clock := newMovedClock()
	clock.take(p)
	stream, done := openApart(p, ctxFor(t, 10*time.Second), srv.locator())
	select {
	case <-entered:
	case <-time.After(5 * time.Second):
		t.Fatal("the keys never reached the host")
	}
	if left := clock.left(); left != afterQuestionTimeout {
		t.Fatalf("the push after the keys is waited for %v, want %v", left, afterQuestionTimeout)
	}
	clock.advance(4 * time.Minute)
	closePush()
	if err := <-done; err != nil {
		t.Fatalf("a push approved after four minutes: %v", err)
	}
	t.Cleanup(func() { (*stream).Close() })
	roundTrip(t, *stream, srv, "approved after four minutes")

	// Never approved: the login gives up at five minutes as answer_stalled, and a Reconnect
	// asks another round, which is another push.
	srv = newTestServer(t)
	srv.install("rex")
	entered, hold = make(chan struct{}), make(chan struct{})
	releaseQuiet := sync.OnceFunc(func() { close(hold) })
	defer releaseQuiet()
	rounds = atomic.Int32{}
	var onceQuiet sync.Once
	srv.set(func(s *testServer) {
		s.configureAuth = func(cfg *ssh.ServerConfig) {
			cfg.NoClientAuth = false
			cfg.PublicKeyCallback = func(ssh.ConnMetadata, ssh.PublicKey) (*ssh.Permissions, error) {
				return nil, &ssh.PartialSuccessError{Next: ssh.ServerAuthCallbacks{KeyboardInteractiveCallback: func(_ ssh.ConnMetadata, ask ssh.KeyboardInteractiveChallenge) (*ssh.Permissions, error) {
					rounds.Add(1)
					onceQuiet.Do(func() { close(entered) })
					if rounds.Load() == 1 {
						<-hold
					}
					if _, err := ask("", "", []string{"Passcode or option (1-1): "}, []bool{true}); err != nil {
						return nil, err
					}
					return nil, nil
				}}}
			}
		}
	})
	p = newTestPool(t, "", answer)
	if err := p.SetIdentities([][]byte{pemKey}); err != nil {
		t.Fatal(err)
	}
	clock = newMovedClock()
	clock.take(p)
	_, done = openApart(p, ctxFor(t, 10*time.Second), srv.locator())
	select {
	case <-entered:
	case <-time.After(5 * time.Second):
		t.Fatal("the keys never reached the host")
	}
	clock.advance(afterQuestionTimeout)
	if e := asError(t, <-done); e.Code != "answer_stalled" || e.Sentence != sentence {
		t.Fatalf("a push nobody approved: %+v\nwant answer_stalled %q", e, sentence)
	}
	if n := srv.Logins(); n != 1 {
		t.Errorf("the pool opened %d connections for the target, want the one login", n)
	}
	releaseQuiet()
	roundTrip(t, mustOpen(t, p, srv.locator()), srv, "after Reconnect")
	if n := rounds.Load(); n != 2 {
		t.Errorf("the Reconnect made %d rounds, want its own push", n)
	}
}

// #786: a question has no time of its own. The pool's queue keeps it, and the login waits
// for it, as long as the login lives: an hour on the pool's clock passes, and a second of
// real time (a time of its own would be a real one), and the question is still the user's.
func TestAQuestionWaitsForTheUserAsLongAsItsLoginLives(t *testing.T) {
	srv := newTestServer(t)
	srv.install("rex")
	srv.set(func(s *testServer) { s.password = "pw" })
	queue := NewQueue() // as the app wires it: Kotlin reads this queue
	p := newTestPool(t, "", queue)
	clock := newMovedClock()
	clock.take(p)
	stream, done := openApart(p, ctxFor(t, 10*time.Second), srv.locator())
	pending := func() Question {
		t.Helper()
		var q Question
		waitFor(t, 5*time.Second, "a question", func() bool {
			live := queue.Pending()
			if len(live) == 1 {
				q = live[0]
				return true
			}
			return false
		})
		return q
	}
	// Every login asks about the host key first; the phone knows it.
	queue.Answer(pending().ID, "trust", true)
	q := pending()
	if q.Kind != "password" {
		t.Fatalf("the question is %+v, want the password's", q)
	}
	clock.advance(time.Hour)
	time.Sleep(time.Second)
	if live := queue.Pending(); len(live) != 1 || live[0].ID != q.ID {
		t.Fatalf("an hour later the queue holds %+v, want the password question %d", live, q.ID)
	}
	stillWaiting(t, "an hour into its question", done)
	// Answered then: the login goes on as if no time had passed.
	if !queue.Answer(q.ID, "pw", true) {
		t.Fatal("the question no longer waited for its answer")
	}
	if err := <-done; err != nil {
		t.Fatalf("a login answered an hour in: %v", err)
	}
	t.Cleanup(func() { (*stream).Close() })
	roundTrip(t, *stream, srv, "an hour after the question")
}

// #786, review of round 1, P1-2 and P2-1: a host that speaks and then holds the login is
// Tailscale's check mode, which sends its approval link as a banner right after the key
// exchange and then blocks on the verdict. That hold gets the wait after a question, 5
// minutes, and one that never comes ends as answer_stalled (a second login would send a
// second link), not as a stall the core retries into one.
func TestACheckModeHoldWaitsFiveMinutes(t *testing.T) {
	const sentence = "127.0.0.1 didn't answer for 5 minutes during SSH sign-in for rex. Reconnect to try again."
	const link = "To authenticate, visit: https://login.example/a/abc123"
	entered, hold := make(chan struct{}), make(chan struct{})
	release := sync.OnceFunc(func() { close(hold) })
	defer release()
	var once sync.Once
	var calls atomic.Int32
	srv := newTestServer(t)
	srv.install("rex")
	srv.set(func(s *testServer) {
		s.configureAuth = func(cfg *ssh.ServerConfig) {
			cfg.BannerCallback = func(ssh.ConnMetadata) string { return link } // the link, after the host key
			cfg.NoClientAuthCallback = func(ssh.ConnMetadata) (*ssh.Permissions, error) {
				if calls.Add(1) > 1 { // the Reconnect's login: the person approved the first one's link
					return nil, nil
				}
				once.Do(func() { close(entered) })
				<-hold // the verdict, which takes the person minutes
				return nil, errors.New("held")
			}
		}
	})
	a := trusting()
	p := newTestPool(t, "", a)
	clock := newMovedClock()
	clock.take(p)
	loc := srv.locator()
	_, done := openApart(p, ctxFor(t, 10*time.Second), loc)
	select {
	case <-entered:
	case <-time.After(5 * time.Second):
		t.Fatal("the hold never began")
	}
	// The link is a banner, not a question: the asker answered the host key's question and was
	// asked nothing else while the host held the login.
	if kinds := kindsOf(a.questions()); len(kinds) != 0 {
		t.Fatalf("the password and prompt questions of the held login: %v, want none", kinds)
	}
	// The link is the banner; the host holds the login from it. The wait after a question then
	// starts, where the 45 s of the host key's rest stood.
	waitFor(t, 5*time.Second, "the hold's wait to start", func() bool { return clock.left() == afterQuestionTimeout })
	clock.advance(afterQuestionTimeout)
	if e := asError(t, <-done); e.Code != "answer_stalled" || e.Sentence != sentence {
		t.Fatalf("a check-mode hold nobody approved: %+v\nwant answer_stalled %q", e, sentence)
	}
	if n := srv.Logins(); n != 1 {
		t.Errorf("the pool opened %d connections for the target, want the one login", n)
	}
	release()
	roundTrip(t, mustOpen(t, p, loc), srv, "after Reconnect")
	if n := srv.Logins(); n != 2 {
		t.Errorf("the Reconnect opened %d connections, want its own", n)
	}
}

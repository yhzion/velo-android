package rexssh

import (
	"context"
	"errors"
	"sync"
	"testing"
	"testing/synctest"
	"time"

	"golang.org/x/crypto/ssh"
)

// Exercise ssh.NewClientConn, not just the queue. In particular the server cannot
// reach the external wait until its zero-question request gets a zero-answer reply.
func TestHostNoticeDuringAuthentication(t *testing.T) {
	const message = "Approve on your other device:\r\n\x1b[32mhttps://example.org/check\x1b[0m"
	const displayed = "Approve on your other device:\nhttps://example.org/check"
	for _, scenario := range []string{"banner-success", "round-question", "round-refusal", "round-forgotten"} {
		t.Run(scenario, func(t *testing.T) {
			srv := newTestServer(t)
			srv.install("rex")
			hold := make(chan struct{})
			release := sync.OnceFunc(func() { close(hold) })
			defer release()
			held := make(chan struct{})
			srv.set(func(s *testServer) {
				s.configureAuth = func(cfg *ssh.ServerConfig) {
					if scenario == "banner-success" {
						cfg.BannerCallback = func(ssh.ConnMetadata) string { return message }
						cfg.NoClientAuthCallback = func(ssh.ConnMetadata) (*ssh.Permissions, error) {
							close(held)
							<-hold
							return nil, nil
						}
						return
					}
					cfg.NoClientAuth = false
					cfg.KeyboardInteractiveCallback = func(_ ssh.ConnMetadata, challenge ssh.KeyboardInteractiveChallenge) (*ssh.Permissions, error) {
						answers, err := challenge("", message, nil, nil)
						if err != nil || len(answers) != 0 {
							return nil, errors.New("expected zero answers")
						}
						close(held)
						<-hold
						if scenario != "round-question" {
							return nil, errors.New("not approved")
						}
						answers, err = challenge("", "Choose one", []string{"Code?"}, []bool{true})
						if err != nil || len(answers) != 1 || answers[0] != "42" {
							return nil, errors.New("wrong answer")
						}
						return nil, nil
					}
				}
			})
			queue := NewQueue()
			pool := newTestPool(t, "", queue)
			loc := srv.locator()
			ctx := ctxFor(t, 10*time.Second)
			done := make(chan error, 1)
			go func() {
				c, err := pool.Open(ctx, loc)
				if err == nil {
					c.Close()
				}
				done <- err
			}()
			pending := func(kind string) (q Question) {
				t.Helper()
				waitFor(t, 4*time.Second, kind, func() bool {
					live := queue.Pending()
					if len(live) == 1 && live[0].Kind == kind {
						q = live[0]
						return true
					}
					return false
				})
				return q
			}
			queue.Answer(pending("hostkey").ID, "trust", true)
			select {
			case <-held:
			case <-ctx.Done():
				t.Fatal("host never reached its external wait")
			}
			q := pending("notice")
			if q.Text != displayed || q.Target != loc || queue.Answer(q.ID, "", false) || queue.Answer(q.ID, "42", true) {
				t.Fatal("wanted a read-only, multiline notice for this login")
			}
			if scenario == "round-forgotten" {
				pool.Forget(loc) // must withdraw even if the host has not released its hold
			} else {
				release()
			}
			if scenario == "round-question" {
				prompt := pending("prompt")
				if prompt.Text != "Choose one\nCode?" || !prompt.Echo {
					t.Fatalf("not an ordinary question: %+v", prompt)
				}
				queue.Answer(prompt.ID, "42", true)
			}
			err := <-done
			switch scenario {
			case "round-refusal":
				if asError(t, err).Code != "login_refused" {
					t.Fatalf("lost host refusal: %v", err)
				}
			case "round-forgotten":
				if asError(t, err).Code != "closed_before_login" {
					t.Fatalf("cancellation misclassified: %v", err)
				}
			default:
				if err != nil {
					t.Fatal(err)
				}
			}
			if live := queue.Pending(); len(live) != 0 {
				t.Fatalf("stale after handshake: %+v", live)
			}
		})
	}
}

// Hold Ask immediately after publication, before its select can run cancellation cleanup.
type heldWait struct {
	context.Context
	release chan struct{}
}

func (c heldWait) Done() <-chan struct{} {
	<-c.release
	return c.Context.Done()
}

func TestForgetImmediatelyRetiresQuestionsAndNotices(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		const locator = "ssh://tester@studio.invalid"
		target, err := ParseTarget(locator)
		if err != nil {
			t.Fatal(err)
		}
		q := NewQueue()
		p := NewPool("", nil, q) // only construct target state; never open a connection
		defer p.CloseAll()
		old := p.target(target).ctx
		l := &login{p: p, t: target, ctx: old}
		l.notice("Old notice")
		defer l.clearNotice()
		held := heldWait{old, make(chan struct{})}
		defer close(held.release)
		prompt := Question{Kind: "prompt", Target: locator, Text: "Code?"}
		go func() {
			if _, ok := q.Ask(held, prompt); ok {
				t.Error("forgotten question received an answer")
			}
		}()
		synctest.Wait()
		time.Sleep(time.Second) // advance the virtual clock past the notice delay
		live := q.Pending()
		if len(live) != 2 || live[0].Kind != "notice" || live[1].Kind != "prompt" {
			t.Fatalf("before forget: %+v", live)
		}
		p.Forget(locator)
		if stale := q.Pending(); len(stale) != 0 {
			t.Fatalf("visible after forget: %+v", stale)
		}
		if q.Answer(live[1].ID, "old", true) {
			t.Fatal("accepted answer after forget")
		}
		fresh := p.target(target).ctx
		answer := make(chan string, 1)
		go func() { text, _ := q.Ask(fresh, prompt); answer <- text }()
		synctest.Wait()
		l.notice("Late old notice")
		if _, ok := q.Ask(old, prompt); ok {
			t.Fatal("late old question was answered")
		}
		time.Sleep(time.Second)
		live = q.Pending()
		if len(live) != 1 || live[0].Kind != "prompt" || !q.Answer(live[0].ID, "fresh", true) || <-answer != "fresh" {
			t.Fatalf("replacement login did not receive its own answer: %+v", live)
		}
	})
}

// A single, non-retried request to the pane owner's opt-in Unix socket beside Rex's
// socket. No shell command, filesystem lookup from terminal output, or extra SSH login.
package rexssh

import (
	"bytes"
	"context"
	"errors"
	"io"
	"path/filepath"
	"regexp"
	"strings"
)

var actionBlock = regexp.MustCompile("^block:([a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12})$")

func (p *Pool) NextAction(ctx context.Context, locator, block, request string) ([]byte, error) {
	id := actionBlock.FindStringSubmatch(block)
	if id == nil || len(request) == 0 || len(request) > 262144 || strings.ContainsAny(request, "\r\n\x00") {
		return nil, errors.New("invalid pane request")
	}
	t, err := ParseTarget(locator)
	if err != nil {
		return nil, err
	}
	tg := p.target(t)
	tg.mu.Lock()
	c := tg.conn
	tg.mu.Unlock()
	if c == nil {
		return nil, errors.New("no existing SSH connection")
	}
	socket := p.store.socket(tg.key)
	if !filepath.IsAbs(socket) {
		return nil, errors.New("no known Rex socket")
	}
	peer := filepath.Join(filepath.Dir(socket), "velo-"+id[1]+".sock")
	conn, err := c.client.DialContext(ctx, "unix", peer)
	if err != nil {
		return nil, err
	}
	defer conn.Close()
	stop := context.AfterFunc(ctx, func() { conn.Close() })
	defer stop()
	if _, err := io.WriteString(conn, request+"\n"); err != nil {
		return nil, err
	}
	const limit = 262144
	body, err := io.ReadAll(io.LimitReader(conn, limit+1))
	if err != nil || len(body) > limit || !bytes.HasSuffix(body, []byte("\n")) {
		return nil, errors.New("incomplete pane response")
	}
	return body, nil
}

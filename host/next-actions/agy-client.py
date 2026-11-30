#!/usr/bin/env python3
"""Interactive ACP client for a single Antigravity pane. Press a number or choose in Velo."""
import asyncio
import json
import os
from pathlib import Path
import secrets
import sys

from pane import focused, private_endpoint

def report(state, permission=False):
    # Static fields only. The dial's actual choices and tool scope stay in ACP memory.
    # https://www.superlogical.com/rex/docs/build/program-status
    if sys.stdout.isatty():
        kind = ":kind=permission" if permission else ""
        print(f"\x1b]7501;id=velo-acp:app=antigravity:state={state}{kind}\x1b\\", end="", flush=True)

class Client:
    def __init__(self, child):
        self.child = child
        self.serial = 0
        self.calls = {}
        self.session = None
        self.pending = None
        self.tools = {}
        self.turn = None

    def send(self, obj):
        self.child.stdin.write((json.dumps(dict(jsonrpc="2.0", **obj)) + "\n").encode())

    async def call(self, method, params):
        self.serial += 1
        key = self.serial
        future = asyncio.get_running_loop().create_future()
        self.calls[key] = future
        self.send(dict(id=key, method=method, params=params))
        try:
            return await future
        finally:
            self.calls.pop(key, None)

    def finish_question(self, outcome):
        token, frame = self.pending
        self.pending = None
        self.send(dict(id=frame["id"], result={"outcome": outcome}))
        report("working")

    async def receive(self):
        while raw := await self.child.stdout.readline():
            event = json.loads(raw)
            method, key = event.get("method"), event.get("id")
            if method is None:
                f = self.calls.get(key)
                if f and not f.done():
                    if "error" in event:
                        f.set_exception(RuntimeError(event["error"].get("message", "ACP error")))
                    else:
                        f.set_result(event.get("result", {}))
                continue
            p = event.get("params", {})
            if p.get("sessionId") == self.session and self.session is not None:
                if method == "session/update":
                    u = p.get("update", {})
                    kind = u.get("sessionUpdate")
                    if kind == "agent_message_chunk" and u.get("content", {}).get("type") == "text":
                        print(u["content"]["text"], end="", flush=True)
                    if kind in ("tool_call", "tool_call_update"):
                        ident = u.get("toolCallId")
                        if isinstance(ident, str):
                            self.tools.setdefault(ident, {}).update({k: u[k] for k in ("toolCallId","title","kind","rawInput","locations","content") if k in u})
                    continue
                if method == "session/request_permission" and key is not None:
                    # ACP can give incremental tool details in session/update. The option IDs
                    # and order always come from this request itself.
                    tool = p.get("toolCall", {})
                    if self.pending:
                        self.finish_question({"outcome":"cancelled"})
                    full = dict(self.tools.get(tool.get("toolCallId"), {}), **tool)
                    p["toolCall"] = full
                    self.pending = (secrets.token_hex(16), event)
                    report("blocked", permission=True)
                    print("\n" + json.dumps(full, ensure_ascii=False), flush=True)
                    for i, option in enumerate(p.get("options", []), 1):
                        print(f"{i}. {option['name']} ({option['kind']})", flush=True)
                    continue
                if method == "session/cancel":
                    if self.pending:
                        self.finish_question({"outcome":"cancelled"})
                    continue
            if key is not None:
                self.send(dict(id=key, error={"code":-32601,"message":"Unsupported client request"}))
        raise EOFError("ACP transport ended")

    async def prompt(self, text):
        try:
            report("working")
            await self.call("session/prompt", {"sessionId":self.session,"prompt":[{"type":"text","text":text}]})
        except RuntimeError as exc:
            print(str(exc), file=sys.stderr)
        finally:
            if self.pending:
                self.finish_question({"outcome":"cancelled"})
            self.tools.clear()
            self.turn = None
            report("done")
            print("\n> ", end="", flush=True)

    def typed(self):
        line = sys.stdin.readline()
        if not line:
            self.closed.set()
            return
        text = line.rstrip("\n")
        if text == "/cancel":
            if self.pending:
                self.finish_question({"outcome":"cancelled"})
            self.send(dict(method="session/cancel", params={"sessionId":self.session}))
        elif self.pending:
            opts = self.pending[1]["params"]["options"]
            if text.isascii() and text.isdigit() and 1 <= int(text) <= len(opts):
                self.finish_question({"outcome":"selected","optionId":opts[int(text)-1]["optionId"]})
        elif text and self.session and self.turn is None:
            self.turn = asyncio.create_task(self.prompt(text))

    async def request(self, reader, writer):
        try:
            row = (await asyncio.wait_for(reader.readline(), 1)).decode().removesuffix("\n").split("\t")
            answer = "CHANGED"
            if len(row) >= 4 and row[3] == os.environ["REX_BLOCK"] and self.pending:
                token, frame = self.pending
                if row[0] == "OPEN" and len(row) == 4:
                    answer = "A\t" + token + "\n" + json.dumps(frame, ensure_ascii=False)
                elif row[0] == "ACP" and len(row) == 6 and row[4] == token:
                    response = json.loads(row[5])
                    opts = frame["params"]["options"]
                    choice = response.get("result",{}).get("outcome",{})
                    correct_id = type(response.get("id")) is type(frame["id"]) and response.get("id") == frame["id"]
                    if (response.get("jsonrpc") == "2.0" and correct_id and choice.get("outcome") == "selected"
                            and choice.get("optionId") in [o["optionId"] for o in opts]
                            and await asyncio.to_thread(focused, *row[1:4])
                            and self.pending is not None and self.pending[0] == token):
                        self.finish_question({"outcome":"selected","optionId":choice["optionId"]})
                        await self.child.stdin.drain()
                        answer = "SENT"
            writer.write((answer+"\n").encode())
            await writer.drain()
        except (OSError, ValueError, asyncio.TimeoutError):
            pass
        finally:
            writer.close()
            await writer.wait_closed()

async def main():
    path = private_endpoint()
    if path.exists():
        raise RuntimeError("A provider already owns this pane.")
    proc = await asyncio.create_subprocess_exec("agy", "acp", stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE, limit=1024*1024)
    client = Client(proc)
    client.closed = asyncio.Event()
    loop = asyncio.get_running_loop()
    read = asyncio.create_task(client.receive())
    server = None
    try:
        async def start():
            hello = await client.call("initialize", {"protocolVersion":1,"clientCapabilities":{},"clientInfo":{"name":"Velo pane","version":"1"}})
            if hello.get("protocolVersion") != 1:
                raise RuntimeError("Unsupported ACP version")
            client.session = (await client.call("session/new", {"cwd":os.getcwd(),"mcpServers":[]}))["sessionId"]
        init = asyncio.create_task(start())
        done, _ = await asyncio.wait((init,read), return_when=asyncio.FIRST_COMPLETED)
        for task in done:
            task.result()
        server = await asyncio.start_unix_server(client.request, path=path, limit=262144)
        path.chmod(0o600)
        print("Antigravity · Type a message or /cancel.\n> ", end="", flush=True)
        report("idle")
        loop.add_reader(sys.stdin.fileno(), client.typed)
        await asyncio.wait((read,asyncio.create_task(client.closed.wait())), return_when=asyncio.FIRST_COMPLETED)
    finally:
        report("clear")
        loop.remove_reader(sys.stdin.fileno())
        if server:
            server.close()
            await server.wait_closed()
            path.unlink(missing_ok=True)
        if proc.returncode is None:
            proc.terminate()
        await proc.wait()
        read.cancel()
        await asyncio.gather(read, return_exceptions=True)

if __name__ == "__main__":
    asyncio.run(main())

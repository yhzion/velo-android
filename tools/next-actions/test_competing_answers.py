#!/usr/bin/env python3
"""Exercise two independent consumers of Velo's ACP host provider on a private Rex server.

Run with python3 tools/next-actions/test_competing_answers.py. The ACP peer offers
choices and records their IDs. It never runs a command or contacts an agent service.
"""
import concurrent.futures
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import unittest

PROVIDER = Path(__file__).resolve().parents[2] / "host/next-actions/agy-client.py"


def fixture_agent():
    def emit(**frame):
        print(json.dumps(dict(jsonrpc="2.0", **frame)), flush=True)

    def ask(request_id):
        options = [
            {"optionId": "once", "name": "Allow once", "kind": "allow_once"},
            {"optionId": "deny", "name": "Deny", "kind": "reject_once"},
        ]
        emit(id=request_id, method="session/request_permission", params={
            "sessionId": "fixture", "toolCall": {"toolCallId": str(request_id), "title": "Read sample?"},
            "options": options,
        })

    request_id = 101
    for line in sys.stdin:
        frame = json.loads(line)
        method = frame.get("method")
        if method == "initialize":
            emit(id=frame["id"], result={"protocolVersion": 1})
        elif method == "session/new":
            emit(id=frame["id"], result={"sessionId": "fixture"})
        elif method == "session/prompt":
            ask(request_id)
        elif "result" in frame:
            with Path("receipts").open("a") as receipts:
                print(json.dumps([frame["id"], frame["result"]["outcome"]["optionId"]]), file=receipts)
            request_id += 1
            ask(request_id)


def wait_for(read):
    deadline = time.monotonic() + 8
    while time.monotonic() < deadline:
        value = read()
        if value:
            return value
        time.sleep(0.03)
    raise AssertionError("Timed out waiting for " + read.__name__)


@unittest.skipUnless(shutil.which("rex"), "requires the Rex CLI")
class CompetingAnswersTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(prefix="velo-acp-")
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        endpoint = self.root / "rex.sock"
        self.url = "unix://" + str(endpoint)
        config = self.root / "init.lua"
        config.touch()
        server = subprocess.Popen(
            ["rex", "server", "run", "--listen", self.url, "--state-dir", str(self.root / "state"), "--config", str(config)],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        )
        def stop():
            server.terminate()
            try:
                server.wait(timeout=5)
            except subprocess.TimeoutExpired:
                server.kill()
                server.wait()
        self.addCleanup(stop)
        wait_for(endpoint.is_socket)
        (self.root / "agy").symlink_to(Path(__file__).resolve())
        session = json.loads(self.rex(
            "session", "new", "Velo competing answers", "-c", str(self.root), "--json", "--",
            "env", "REX_SERVER=" + self.url, "PATH=" + str(self.root) + ":" + os.environ["PATH"],
            sys.executable, str(PROVIDER),
        ))
        self.session = session["session_id"]
        self.addCleanup(self.rex, "session", "kill", self.session)
        window = session["initial_windows"][0]
        self.window = window["window_id"]
        self.block = window["block_ids"][0]
        self.endpoint = self.root / ("velo-" + self.block.removeprefix("block:") + ".sock")
        wait_for(self.endpoint.is_socket)
        wait_for(lambda: "Type a message" in self.rex("capture", "-s", self.session, "-b", self.block, "--trim"))
        self.type_input("Show the sample choice.\r")

    def rex(self, *args):
        return subprocess.check_output(["rex", "-S", self.url, "--autostart=false", *args], text=True, timeout=8)

    def type_input(self, text):
        self.rex("block", "call", "-s", self.session, "-b", self.block, "write", json.dumps({"data": text}))

    def exchange(self, operation, *args):
        fields = [operation, self.session, self.window, self.block, *args]
        with socket.socket(socket.AF_UNIX) as sock:
            sock.settimeout(4)
            sock.connect(str(self.endpoint))
            sock.sendall(("\t".join(fields) + "\n").encode())
            with sock.makefile() as reader:
                return reader.read().rstrip("\n")

    def question(self, expected_id):
        def read_question():
            header, _, data = self.exchange("OPEN").partition("\n")
            if header.startswith("A\t") and json.loads(data)["id"] == expected_id:
                return header.split("\t")[1], expected_id
        return wait_for(read_question)

    def choose(self, question, option):
        token, request_id = question
        response = {"jsonrpc": "2.0", "id": request_id, "result": {"outcome": {"outcome": "selected", "optionId": option}}}
        return self.exchange("ACP", token, json.dumps(response))

    def test_concurrent_confirmations_and_a_terminal_answer(self):
        first = self.question(101)
        self.assertEqual(first, self.question(101))
        ready = threading.Barrier(2, timeout=4)
        def competing_choice(option):
            ready.wait()
            return self.choose(first, option)

        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            replies = dict(zip(("once", "deny"), pool.map(competing_choice, ("once", "deny"))))
        self.assertCountEqual(replies.values(), ["SENT", "CHANGED"])
        winner = next(option for option, reply in replies.items() if reply == "SENT")

        second = self.question(102)
        self.assertEqual(self.choose(first, "deny"), "CHANGED")
        self.type_input("2\r")
        third = self.question(103)
        self.assertEqual(self.choose(second, "once"), "CHANGED")
        self.assertEqual(self.choose(third, "once"), "SENT")
        self.question(104)
        received = [json.loads(line) for line in (self.root / "receipts").read_text().splitlines()]
        self.assertEqual(received, [[101, winner], [102, "deny"], [103, "once"]])


if __name__ == "__main__":
    if sys.argv[1:] == ["acp"]:
        fixture_agent()
    else:
        unittest.main()

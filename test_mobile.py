"""Exercise the SSH companion without a phone, a running Herdr server or real user files."""
import json
import os
from pathlib import Path
import runpy
from unittest.mock import Mock, patch

from test_list_sessions import SessionFixture
from test_herdr import pane

mobile = runpy.run_path(str(Path(__file__).with_name("list-sessions-mobile")))
s = mobile["s"]


class MobileTests(SessionFixture):
    def setUp(self):
        super().setUp()
        self.bridge = mobile["Bridge"]()
        self.api = self.bridge.request.__globals__
        self.calls = []
        self.panes = [pane(1, self.parent, "idle")]
        self.marker_dir = self.repo.parent / "config/projects"
        for obj, name, value in [(s, "herdr", self.cli), (s, "ROOT", self.marker_dir)]:
            mock = patch.object(obj, name, value)
            mock.start()
            self.addCleanup(mock.stop)
        for mapping, changes in [
                (self.api, dict(h=self.cli)),
                (s.Herdr.poll.__globals__, dict(herdr=self.cli, ROOT=self.marker_dir,
                                                CODEX_HOME=self.repo.parent / "codex"))]:
            mock = patch.dict(mapping, changes)
            mock.start()
            self.addCleanup(mock.stop)

    def cli(self, *args, **kwargs):
        self.calls.append(args)
        if args[:2] == ("workspace", "list"):
            return dict(workspaces=[dict(workspace_id="w1", tab_count=1, label="Dev", focused=True)])
        if args[:2] == ("tab", "list"):
            return dict(tabs=[dict(tab_id="w1:t1", number=1, label="Main")])
        if args[:2] == ("tab", "get"):
            return dict(tab=dict(label="Main"))
        if args[:2] == ("pane", "get"):
            return dict(pane=self.panes[0])
        if args[:2] == ("pane", "list"):
            return dict(panes=self.panes)
        if args[:2] == ("tab", "create"):
            self.panes.append(pane(2))
            return dict(root_pane=self.panes[-1])
        return {}

    def ask(self, op, **kw):
        return self.bridge.request(dict(workspace="w1", op=op, **kw))

    def read(self, **kw):
        return self.ask("read", pane="w1:p1", terminal="term_1", **kw)

    def test_chat_incremental_claude_and_private_content(self):
        initial = self.read(view="auto", session="ignore-client-id")
        self.assertEqual(initial["messages"], [dict(role="user", text="review changes"),
                                                dict(role="assistant", text="tests passed")])
        path = self.marker_dir / self.parent["project"] / (self.parent["id"] + ".jsonl")
        answer = "## Results\n\n```python\n    print(1)\n```"
        with path.open("a") as stream:
            print(json.dumps(dict(type="user", isMeta=True, message=dict(content="private"))), file=stream)
            stream.write(json.dumps(dict(type="assistant", message=dict(content=answer))))
        self.assertNotIn("messages", self.read(view="chat", version=initial["version"]))
        with path.open("a") as stream:
            stream.write("\n")
        updated = self.read(view="chat", version=initial["version"])
        self.assertEqual(updated["messages"], initial["messages"] + [dict(role="assistant", text=answer)])
        path.write_text(json.dumps(dict(type="user", message=dict(content="new"))) + "\n")
        self.assertEqual(self.read(view="chat")["messages"], [dict(role="user", text="new")])

    def test_image_must_be_linked_by_active_chat_and_inside_its_directory(self):
        import base64
        self.panes[0]["foreground_cwd"] = str(self.repo)
        target = dict(pane="w1:p1", terminal="term_1", session=self.parent["id"], agent="claude")
        directory = self.repo / "proofstream/results"
        directory.mkdir(parents=True)
        source = "./proofstream/results/decode.png"
        data = b"\x89PNG\r\n\x1a\n" + b"example"
        (directory / "decode.png").write_bytes(data)
        (directory / "other.png").write_bytes(data)
        (directory / "fig 1.png").write_bytes(data)
        (self.repo.parent / "outside.png").write_bytes(data)
        (self.repo / "escape.png").symlink_to(self.repo.parent / "outside.png")
        (self.repo / "wrong.png").write_text("private text")
        (self.repo / "big.png").write_bytes(data)
        with (self.repo / "big.png").open("ab") as file:
            file.truncate(mobile["MAX_IMAGE"]+1)
        escaped = '<proofstream/results/fig%201.png> "Title"'
        blocked = ["../outside.png", "escape.png", "missing.png", "wrong.png", "big.png",
                   "https://example.org/external.png", "file:///etc/passwd", "//example.org/file.png"]
        text = "\n".join("![Decoder performance]("+ref+")" for ref in [source, escaped]+blocked)
        with next(self.marker_dir.glob("*/*.jsonl")).open("a") as f:
            print(json.dumps(dict(type="assistant",message=dict(content=text))),file=f)
        for ref in (source,escaped):
            reply = self.ask("image",source=ref,**target)
            self.assertEqual(base64.b64decode(reply["image"]),data)
        for ref in blocked+["./proofstream/results/other.png"]:
            with self.subTest(ref=ref),self.assertRaises(s.SessionError):
                self.ask("image",source=ref,cwd=str(self.repo.parent),**target)
        with self.assertRaisesRegex(s.SessionError,"occupant changed"):
            self.ask("image",source=source,**dict(target,session="stale"))
        self.assertNotIn("image",self.read(view="chat"))

    def test_download_stream_and_nested_markdown_are_bound_to_chat(self):
        import io
        import hashlib
        self.panes[0]["foreground_cwd"] = str(self.repo)
        folder = self.repo / "report"
        folder.mkdir()
        data = bytes(range(256)) * 17000
        (folder/"files.zip").write_bytes(data)
        (folder/"paper notes.md").write_text("[Archive](files.zip)\n[Outside](../../outside.pdf)")
        (self.repo.parent/"outside.pdf").write_bytes(b"unrelated")
        (folder/"redirect.pdf").symlink_to(self.repo.parent/"outside.pdf")
        ref = "report/paper%20notes.md"
        with next(self.marker_dir.glob("*/*.jsonl")).open("a") as f:
            print(json.dumps(dict(type="assistant",message=dict(content=f"[Report]({ref}) "
                "[Test](report/redirect.pdf) [Web](https://example.org/a.pdf)"))),file=f)
        req = dict(op="download", workspace="w1", pane="w1:p1", terminal="term_1",
                   session=self.parent["id"], agent="claude", source="files.zip", parents=[ref])
        output = io.BytesIO()
        mobile["download"](req, output)
        output.seek(0)
        self.assertEqual(json.loads(output.readline()),dict(size=len(data),name="files.zip"))
        self.assertEqual(output.read(len(data)),data)
        self.assertEqual(output.read(),hashlib.sha256(data).digest())
        for changes in (dict(session="stale"), dict(terminal="stale"), dict(source="../../outside.pdf"),
                        dict(source="report/files.zip",parents=[]), dict(source="report/redirect.pdf",parents=[]),
                        dict(source="https://example.org/a.pdf",parents=[]),dict(parents=[ref]*7)):
            with self.subTest(changes=changes), self.assertRaises(s.SessionError):
                mobile["download"](dict(req,**changes),io.BytesIO())

    def test_codex_chat_and_event_fallback(self):
        ref = dict(self.parent, agent="codex")
        self.panes[0] = pane(1, ref, "working")
        path = self.repo.parent / "codex/sessions" / ("rollout-" + ref["id"] + ".jsonl")
        path.parent.mkdir(parents=True)
        def record(kind, **data):
            with path.open("a") as stream:
                print(json.dumps(dict(type=kind, payload=data)), file=stream)
        with patch.object(s, "CODEX_HOME", self.repo.parent / "codex"):
            record("event_msg", type="agent_message", message="reply")
            self.assertEqual(self.read(view="auto")["messages"], [dict(role="assistant", text="reply")])
            record("response_item", type="message", role="developer", content="private")
            record("response_item", type="reasoning", content="private")
            record("response_item", type="message", role="user", content="<environment_context>...")
            record("response_item", type="message", role="user", content="show tests")
            record("response_item", type="message", role="assistant",
                   content=[dict(type="output_text", text="reply"), dict(type="other", text="private")])
            self.assertEqual(self.read(view="auto")["messages"],
                             [dict(role="user", text="show tests"), dict(role="assistant", text="reply")])

    def test_codex_chat_without_a_hook_needs_one_foreground_writer(self):
        from test_agents import write_codex
        proc = self.repo.parent / "proc"
        fd = proc / "123/fd"
        fd.mkdir(parents=True)
        args = fd.parent / "cmdline"
        args.write_bytes(b"codex\0--no-daemon\0")
        home = self.repo.parent / "codex"
        self.panes[0] = dict(pane(1), agent="codex")
        info = dict(pane_id="w1:p1", foreground_processes=[dict(pid=123, name="codex")])

        def cli(*argv):
            if argv == ("pane", "process-info", "--pane", "w1:p1"):
                return dict(process_info=info)
            return self.cli(*argv)

        def writer(n, **kw):
            ref = write_codex(self.repo, **kw)
            (fd / str(n)).symlink_to(next(home.rglob("*" + ref["id"] + ".jsonl")))
            (fd / str(n+1)).symlink_to(home / "thread-writer-locks" / (ref["id"] + ".lock"))
            return ref["id"]

        lookup = mobile["codex_process_session"]
        with patch.object(s, "CODEX_HOME", home), patch.dict(
                self.api, h=cli, codex_process_session=lambda p: lookup(p, proc)):
            sid = writer(4)
            writer(6, source={"subagent": {"other": "guardian"}})
            result = self.read(view="auto", session="ignored")
            self.assertEqual(result["pane"]["session"], sid)
            self.assertEqual(result["messages"][-1]["text"], "verified")
            args.write_bytes(b"codex\0")
            self.assertIsNone(lookup(self.panes[0], proc))
            args.write_bytes(b"codex\0--no-daemon\0")
            writer(8)
            self.assertIsNone(lookup(self.panes[0], proc))
            (fd / "9").unlink()
            self.assertEqual(lookup(self.panes[0], proc), ("codex", sid))
            (fd / "5").unlink()
            self.assertIsNone(lookup(self.panes[0], proc))

    def test_chat_does_not_reuse_previous_occupants_transcript(self):
        original = self.read(view="chat")["messages"]
        other = dict(self.parent, id="eafdd167-2519-45b5-8503-6d7ba3e16db6")
        self.panes[0] = pane(1, other, "idle")
        with patch("subprocess.run") as run:
            run.return_value.returncode = 0
            run.return_value.stdout = b"Second pane"
            result = self.read(view="auto", session=self.parent["id"])
            self.assertNotIn("messages", result)
            self.assertEqual(result["text"], "Second pane")
        self.panes[0] = pane(1, self.parent, "idle")
        self.assertEqual(self.read(view="chat")["messages"], original)

    def test_chat_bounds_large_transcripts_and_message_count(self):
        path = self.marker_dir / self.parent["project"] / (self.parent["id"] + ".jsonl")
        with path.open("a") as stream:
            print("x" * (4 * 1024 * 1024), file=stream)
            for i in range(50):
                print(json.dumps(dict(type="user", message=dict(content=str(i)))), file=stream)
        result = self.read(view="auto")
        self.assertEqual([m["text"] for m in result["messages"]], list(map(str, range(10, 50))))

    def test_legacy_terminal_ansi_history_and_blocked_prompt(self):
        with patch("subprocess.run") as run:
            run.return_value.returncode = 0
            run.return_value.stdout = b"approve?"
            self.assertEqual(self.read()["text"], "approve?")
            self.assertNotIn("--ansi", run.call_args.args[0])
            self.panes[0]["agent_status"] = "blocked"
            self.assertEqual(self.read(view="auto")["text"], "approve?")
            self.assertIn("--ansi", run.call_args.args[0])
            self.assertIn("messages", self.read(view="chat"))
            self.read(view="history")
            self.assertIn("recent", run.call_args.args[0])
            self.panes[0] = pane(1)
            self.assertEqual(self.read(view="auto")["text"], "approve?")

    def test_tabs_and_tree_no_desktop_focus(self):
        self.assertEqual(self.ask("workspaces")["spaces"][0]["name"], "Dev")
        tab = self.ask("tabs")["tabs"][0]
        self.assertEqual(tab["panes"][0]["session"], self.parent["id"])
        self.assertEqual(tab["panes"][0]["chat"], "review changes")
        rows = self.ask("tree")["rows"]
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["tabName"], tab["label"])
        self.assertEqual(rows[0]["chat"], tab["panes"][0]["chat"])
        self.assertEqual(rows[0]["status"], "Idle")
        self.assertNotIn("dialogue", rows[0])
        self.assertEqual(self.ask("launch", id=self.parent["id"], action="resume")["pane"], "w1:p1")
        self.assertFalse(any("focus" in c or "create" in c for c in self.calls))

    def test_titles_follow_the_pane_and_refresh_without_building_the_tree(self):
        sid = self.parent["id"]
        path = self.marker_dir / self.parent["project"] / (sid + ".jsonl")
        with patch.object(s, "parse", wraps=s.parse) as parse:
            for _ in range(2):
                self.assertEqual(self.ask("tabs")["tabs"][0]["panes"][0]["chat"], "review changes")
            self.assertEqual(parse.call_count, 1)
            with path.open("a") as stream:
                for title in ("Old", "Updated"):
                    print(json.dumps(dict(type="ai-title", aiTitle=title)), file=stream)
            self.assertEqual(self.ask("tabs")["tabs"][0]["panes"][0]["chat"], "Updated")
        self.panes[0] = pane(1, dict(self.parent, agent="codex"))
        home = self.repo.parent / "codex"
        home.mkdir(exist_ok=True)
        (home / "session_index.jsonl").write_text(json.dumps(dict(id=sid, thread_name="Different agent")))
        self.assertEqual(self.ask("tabs")["tabs"][0]["panes"][0]["chat"], "Different agent")
        self.assertEqual(self.ask("tree")["rows"][0]["tabName"], "")
        self.panes[0] = pane(1)
        self.assertNotIn("chat", self.ask("tabs")["tabs"][0]["panes"][0])
        self.assertEqual(self.ask("tabs", sessions=True)["live"], {})

    def test_live_labels_prefer_selected_workspace_and_handle_closed_sessions(self):
        self.panes.insert(0, dict(pane(2, self.parent, "working"), workspace_id="w2", tab_id="w2:t2"))
        key = "claude:" + self.parent["id"]
        self.assertEqual(self.ask("tabs", sessions=True)["live"][key], dict(tabName="Main", status="idle"))
        self.panes = [pane(1)]
        closed = self.ask("tree")["rows"][0]
        self.assertEqual((closed["tabName"], closed["name"], closed["status"]), ("", "review changes", "Closed"))

    def test_integration_badge_is_separate_from_agent_status(self):
        info = dict(state="original", target="sessions/main", commit="a" * 40)
        row = dict(self.parent, title="Test", depth=1, connector="└──", integration=info, dirty=True)
        with patch.object(s, "local_sessions", return_value=[row]):
            mobile_row = self.ask("tree", cwd=str(self.repo))["rows"][0]
        self.assertEqual(mobile_row["status"], "Idle")
        self.assertEqual(mobile_row["integration"], info)
        self.assertTrue(mobile_row["dirty"])
        self.assertEqual(mobile_row["merged"], "")

    def test_commit_badge_counts_only_included_commits(self):
        row = dict(self.parent, title="Test", depth=1, connector="└──",
                   commits=[dict(source="inferred", included=True), dict(source="hook", included=True),
                            dict(source="hook", included=False)])
        with patch.object(s, "local_sessions", return_value=[row]):
            mobile_row = self.ask("tree", cwd=str(self.repo))["rows"][0]
        self.assertEqual((mobile_row["committed"], mobile_row["inferred"]), (2, 1))
        self.assertIsNone(mobile_row["integration"])

    def test_branch_opens_real_picker_job_with_selected_agent(self):
        self.ask("tree", cwd=str(self.repo))
        result = self.ask("launch", id=self.parent["id"], action="branch", child="codex")
        self.assertEqual(result["pane"], "w1:p2")
        self.assertIn("--no-focus", self.calls[-2])
        self.assertEqual(self.calls[-1][:3], ("pane", "run", "w1:p2"))
        job = next((s.state_dir() / "herdr").glob("*.job"))
        self.assertEqual(job.stat().st_mode & 0o777, 0o600)
        terminal, action, ref = json.loads(job.read_text())
        self.assertEqual((terminal, action, ref["child_agent"]), ("term_2", "branch", "codex"))

    def test_both_independent_modes_dispatch_while_source_is_busy(self):
        self.panes[0]["agent_status"] = "working"
        self.ask("tree", cwd=str(self.repo))
        for kind in ("independent", "independent+ids"):
            self.ask("launch", id=self.parent["id"], action=kind, child="codex")
            job, = (s.state_dir() / "herdr").glob("*.job")
            terminal, action, ref = json.loads(job.read_text())
            self.assertEqual((terminal, action, ref["child_agent"]), ("term_2", kind, "codex"))
            self.assertNotIn("busy_source", ref)
            job.unlink()

    def test_chat_skips_plain_setup_turn_and_keeps_requested_introduction(self):
        def message(text):
            return mobile["conversation_line"]("codex", dict(type="event_msg",
                payload=dict(type="user_message", message=text)))
        self.assertIsNone(message(s.READY_PROMPT))
        self.assertIsNone(message("Reply only 'Ready' and wait for my task. Do not use tools or read files."))
        intro = s.independent_intro(s.new_link(self.parent, "independent+ids", "review"))
        self.assertEqual(message(intro), dict(role="user", text=intro))
        self.assertEqual(message("Ready to review?")["text"], "Ready to review?")

    def test_stats_filters_reuse_index_until_refresh_without_touching_tabs(self):
        with patch.object(s,"activity_index",return_value=([],[])) as scan:
            report=self.ask("stats",period=30)
            self.assertEqual(report["period"],30)
            self.assertEqual(report["totals"]["messages"],0)
            self.assertEqual(self.ask("stats",period=1,project="/gone")["project"],"")
            scan.assert_called_once()
            self.ask("stats",refresh=True)
            self.assertEqual(scan.call_count,2)
            for invalid in (True,-1,999,"7"):
                with self.assertRaises(s.SessionError):
                    self.ask("stats",period=invalid)
        self.assertFalse(self.calls)

    def test_directory_dropdown_includes_both_agents_live_and_recent_paths(self):
        from test_agents import write_codex
        recent, codex, live, linked = [self.repo.parent/name for name in ("old folder","codex project","live","linked")]
        for folder in (recent, codex, live, linked):
            folder.mkdir()
        write_codex(codex)
        self.panes[0].update(cwd=str(self.repo), foreground_cwd=str(live))
        alias = self.repo.parent / "duplicate"
        alias.symlink_to(self.repo)
        missing = self.repo.parent / "deleted"
        ref = dict(self.parent, cwd=str(linked), project=s.encode(linked))
        link = dict(child=ref, parent=self.parent, main=self.parent)
        with patch.object(s,"load_links",return_value={"id":link}):
            result = self.ask("directories",recent=[str(missing), str(recent), str(alias), str(self.repo)])
        self.assertEqual(result["recent"],[str(recent),str(self.repo)])
        self.assertEqual(result["paths"][:2],result["recent"])
        self.assertEqual(set(result["paths"]),set(map(str,[recent,self.repo,codex,live,linked,Path.home()])))
        self.assertEqual(len(result["paths"]),len(set(result["paths"])))
        self.assertEqual(self.calls,[("pane","list")])
        self.assertNotIn("review changes",json.dumps(result))
        with self.assertRaises(s.SessionError):
            self.ask("directories",recent="not an array")

    def test_codex_tab_keeps_session_start_in_the_new_pane(self):
        for help_text, expected in [(b"Options:\n  --no-daemon  Run locally", "codex --no-daemon"),
                                    (b"Options:\n  --help", "codex")]:
            with self.subTest(help_text=help_text), patch("subprocess.run", return_value=Mock(
                    stdout=help_text, returncode=0)) as probe:
                self.ask("new", kind="codex", label="Session", cwd=str(self.repo))
                self.assertEqual(probe.call_args.args[0], ["codex", "--help"])
                self.assertEqual(self.calls[-1], ("pane", "run", "w1:p2", expected))
        with patch("subprocess.run", side_effect=FileNotFoundError):
            self.ask("new", kind="codex", label="Session", cwd=str(self.repo))
            self.assertEqual(self.calls[-1][-1], "codex")

    @patch.object(s, "herdr_codex_args", return_value=[])
    def test_directory_dropdown_uses_launch_location_and_new_tab_uses_exact_path(self, probe):
        nested = self.repo / "nested"
        nested.mkdir()
        log = next(self.marker_dir.glob("*/*.jsonl"))
        with log.open("a") as stream:
            print(json.dumps(dict(type="assistant",cwd=str(nested))),file=stream)
        choices = self.ask("directories")["paths"]
        self.assertIn(str(self.repo),choices)
        self.assertNotIn(str(nested),choices)
        for kind in ("claude","codex","shell","picker"):
            self.calls.clear()
            result=self.ask("new",kind=kind,label="Session",cwd=str(self.repo))
            self.assertEqual(result["cwd"],str(self.repo))
            self.assertEqual(self.calls[0],("tab","create","--workspace","w1","--cwd",str(self.repo),
                                           "--label","Session","--no-focus"))
            if kind!="shell":
                self.assertNotIn(str(self.repo),self.calls[1][-1])
        probe.assert_called_once_with()
        self.calls.clear()
        with self.assertRaisesRegex(s.SessionError,"does not exist"):
            self.ask("new",kind="claude",label="Session",cwd=str(nested/"missing"))
        self.assertFalse(self.calls)

    def test_busy_handover_asks_in_mobile_terminal_before_starting(self):
        self.panes[0]["agent_status"] = "working"
        self.ask("tree", cwd=str(self.repo))
        for answer in ("", "y"):
            self.ask("launch", id=self.parent["id"], action="fork", child="codex")
            job, = (s.state_dir() / "herdr").glob("*.job")
            action = Mock()
            with patch.dict(os.environ, HERDR_PANE_ID="w1:p2", HERDR_TAB_ID="w1:t2", HERDR_WORKSPACE_ID="w1"), \
                    patch("builtins.input", return_value=answer) as prompt, \
                    patch.dict(s.run_herdr_job.__globals__, session_action=action):
                s.run_herdr_job(job.stem)
                prompt.assert_called_once()
                self.assertEqual(action.call_count, int(answer == "y"))
            self.panes.pop()

    def test_occupant_guard_and_prompt_routing(self):
        target = dict(pane="w1:p1", terminal="term_1", session=self.parent["id"], agent="claude")
        self.ask("send", text="hello\nworld", **target)
        self.assertEqual(self.calls[-1], ("agent", "prompt", "w1:p1", "hello\nworld"))
        self.panes[0]["agent_status"] = "blocked"
        with self.assertRaisesRegex(s.SessionError, "isn't ready"):
            self.ask("send", text="hello", **target)
        self.ask("key", key="enter", **target)
        self.assertEqual(self.calls[-1], ("pane", "send-keys", "w1:p1", "enter"))
        self.panes[0] = pane(1)
        for op in ("send", "key", "close"):
            with self.assertRaisesRegex(s.SessionError, "occupant changed"):
                self.ask(op, **target)
        self.panes[0]["terminal_id"] = "replacement"
        with self.assertRaisesRegex(s.SessionError, "Terminal changed"):
            self.ask("read", **target)

    def test_live_typing_preserves_order_and_never_implies_enter(self):
        for agent,status in [("codex","working"),("claude","blocked"),("","unknown")]:
            with self.subTest(agent=agent):
                self.panes[0] = pane(1, dict(self.parent,agent=agent) if agent else None,status)
                target = dict(pane="w1:p1",terminal="term_1",session=self.parent["id"] if agent else "",agent=agent)
                self.calls.clear()
                with patch.dict(self.api,terminal_screen=lambda pid:"model picker"):
                    result=self.ask("type",keys=list("/model"),**target)
                    self.assertEqual(result,{"text":"model picker"})
                    self.assertEqual(self.calls, [("pane","get","w1:p1"),
                        ("pane","send-keys","w1:p1","/","m","o","d","e","l")])
                    self.ask("type",keys=["down","up","enter","escape"],**target)
                    self.assertEqual(self.calls[-1],("pane","send-keys","w1:p1","down","up","enter","escape"))
                    self.ask("type",keys=["é"," ","🙂","ctrl-a","shift-tab","home","delete","end","X"],**target)
                    self.assertEqual(self.calls[-3:],[
                        ("pane","send-keys","w1:p1","é","space","🙂","ctrl+a","shift+tab"),
                        ("pane","send-text","w1:p1","\x1b[H\x1b[3~\x1b[F"),
                        ("pane","send-keys","w1:p1","X")])
                self.ask("key",key="ctrl-c",**target)
                self.assertEqual(self.calls[-1],("pane","send-keys","w1:p1","ctrl+c"))
                self.ask("key",key="pageup",**target)
                self.assertEqual(self.calls[-1],("pane","send-text","w1:p1","\x1b[5~"))

    def test_live_typing_rejects_changed_target_and_invalid_batch_before_writing(self):
        target=dict(pane="w1:p1",terminal="term_1",session=self.parent["id"],agent="claude")
        for keys in ([],["x"]*129,["enter","\n"],["a","bad-key"],["\x1b"],[""],"hello",[1]):
            with self.subTest(keys=keys),self.assertRaises(s.SessionError):
                self.ask("type",keys=keys,**target)
        for changed in (dict(session="other"),dict(agent="codex"),dict(terminal="reused")):
            with self.assertRaises(s.SessionError):
                self.ask("type",keys=["enter"],**dict(target,**changed))
        self.assertTrue(all(c[:2]==("pane","get") for c in self.calls))

    def test_send_now_stop_and_blocked_agent(self):
        target = dict(pane="w1:p1", terminal="term_1", session=self.parent["id"])
        for name in ("codex", "claude"):
            target["agent"] = name
            self.panes[0] = pane(1, dict(self.parent, agent=name), "working")
            self.ask("send", text="different direction", **target)
            self.assertEqual(self.calls[-1], ("agent", "prompt", "w1:p1", "different direction"))
            self.ask("stop", **target)
            self.assertEqual(self.calls[-1], ("pane", "send-keys", "w1:p1", "escape"))
            self.panes[0]["agent_status"] = "blocked"
            for op in ("send", "stop"):
                with self.assertRaises(s.SessionError):
                    self.ask(op, text="no", **target)
            self.panes[0]["agent_status"] = "idle"
            with self.assertRaises(s.SessionError):
                self.ask("stop", **target)
            with self.assertRaisesRegex(s.SessionError, "occupant changed"):
                self.ask("stop", **dict(target, session="stale"))

    def queue_setup(self):
        worker = patch("subprocess.Popen")
        start = worker.start()
        self.addCleanup(worker.stop)
        start.return_value.pid = os.getpid()
        target = dict(pane="w1:p1", terminal="term_1", session=self.parent["id"], agent="claude")
        self.panes[0]["agent_status"] = "working"
        self.assertEqual(self.ask("enqueue", text="first", **target)["count"], 1)
        path = next((self.marker_dir.parent/"list-sessions/mobile-queue").glob("*.json"))
        self.assertEqual(path.stat().st_mode & 0o777, 0o600)
        self.assertTrue(start.call_args.kwargs["start_new_session"])
        self.assertNotIn("first", str(start.call_args))
        return target, path, start.call_args.args[0][-1], start

    def test_queue_is_fifo_and_waits_for_stable_idle_per_turn(self):
        target, path, token, start = self.queue_setup()
        self.ask("enqueue", text="second", **target)
        start.assert_called_once()
        step = mobile["queue_step"]
        self.assertEqual(step(path, token, None, 1), (True, None))
        self.panes[0]["agent_status"] = "idle"
        self.assertEqual(step(path, token, None, 2), (True, 2))
        self.panes[0]["agent_status"] = "blocked"
        self.assertEqual(step(path, token, 2, 8), (True, None))
        self.panes[0]["agent_status"] = "done"
        self.assertEqual(step(path, token, None, 10), (True, 10))
        self.assertEqual(step(path, token, 10, 11), (True, 10))
        self.assertFalse(any(c[:2] == ("agent", "prompt") for c in self.calls))
        self.assertEqual(step(path, token, 10, 15), (True, None))
        self.assertEqual(self.calls[-1][:4], ("agent", "prompt", "w1:p1", "first"))
        self.assertEqual(self.read(view="chat")["queue"]["count"], 1)
        self.assertEqual(step(path, token, None, 16), (True, 16))
        self.assertEqual(step(path, token, 16, 21), (False, None))
        self.assertEqual(self.calls[-1][:4], ("agent", "prompt", "w1:p1", "second"))
        self.assertFalse(path.exists())

    def test_queue_cancellation_and_reused_pane(self):
        target, path, token, start = self.queue_setup()
        item = self.ask("queue-list", **target)["items"][0]
        self.assertEqual(self.ask("unqueue", item=item["id"], **target)["count"], 0)
        self.ask("enqueue", text="new", **target)
        self.assertEqual(mobile["queue_step"](path, token, 0, 10), (False, None))
        self.panes[0]["terminal_id"] = "replacement"
        self.panes[0]["agent_status"] = "idle"
        self.assertEqual(mobile["queue_step"](path, start.call_args.args[0][-1], 0, 10), (False, None))
        self.assertIn("paused", mobile["load_queue"](path)["error"])
        self.assertFalse(any(c[:2] == ("agent", "prompt") for c in self.calls))
        self.panes[0] = dict(pane(1), agent="claude")
        with self.assertRaisesRegex(s.SessionError, "confirmed"):
            self.ask("enqueue", text="hello", **dict(target, session=""))

    def test_queue_pauses_on_ambiguous_delivery_without_replay(self):
        target, path, token, start = self.queue_setup()
        self.panes[0]["agent_status"] = "idle"
        def fail(*args, **kwargs):
            if args[:2] == ("agent", "prompt"):
                raise s.SessionError("lost reply")
            return self.cli(*args, **kwargs)
        with patch.dict(self.api, h=fail):
            self.assertEqual(mobile["queue_step"](path, token, 0, 10), (False, None))
        self.assertIn("uncertain", self.ask("queue-list", **target)["error"])
        self.assertEqual(mobile["queue_step"](path, token, 0, 18), (False, None))
        self.assertEqual(self.ask("queue-resume", **target)["count"], 1)
        self.assertEqual(start.call_count, 2)
        self.assertNotEqual(token, start.call_args.args[0][-1])

    def test_dictation_hints_validation_and_private_audio(self):
        import base64
        home = self.repo.parent/"voice"
        for part in ("venv/bin/python", "small/model.bin"):
            (home/part).parent.mkdir(parents=True)
            (home/part).touch()
        target = dict(pane="w1:p1", terminal="term_1", session=self.parent["id"], agent="claude")
        pcm = b"\xff\xfe"*80000
        data = base64.urlsafe_b64encode(pcm).decode()
        self.panes[0]["cwd"] = str(self.repo)
        with patch.dict(self.api, VOICE_HOME=home), patch("subprocess.run", side_effect=[
                Mock(returncode=0, stdout="session/opwidth\nmain\n"),
                Mock(returncode=0, stdout=b"Merge opwidth.")]) as run:
            with self.assertRaisesRegex(s.SessionError, "occupant changed"):
                self.ask("dictate", audio=data, **dict(target, session="wrong"))
            for invalid in ("not base64!", "AAAA", data+"="*3000000):
                with self.assertRaises(s.SessionError):
                    self.ask("dictate", audio=invalid, **target)
            self.assertEqual(self.ask("dictate", audio=data, draft="MLIR and spire-hdl", **target),
                             dict(text="Merge opwidth."))
            hints, sent = run.call_args.kwargs["input"].split(b"\n", 1)
            self.assertEqual(sent, pcm)
            for term in (b"MLIR", b"spire-hdl", b"opwidth"):
                self.assertIn(term, hints)
            self.assertNotIn(b"review changes", hints)
            self.assertNotIn("MLIR", str(run.call_args.args))
            self.assertEqual(run.call_args.kwargs["env"]["HF_HUB_OFFLINE"], "1")
            self.assertFalse(any(c[:2] == ("agent", "prompt") for c in self.calls))

    def test_input_close_and_launch_guards(self):
        self.panes[0] = pane(1)
        target = dict(pane="w1:p1", terminal="term_1", session="", agent="")
        for op, extra in (("close", {}), ("key", dict(key="arbitrary")), ("send", dict(text="a\nb")),
                          ("new", dict(kind="unknown")), ("send", dict(text="x\r"))):
            with self.assertRaises(s.SessionError):
                self.ask(op, **target, **extra)
        self.assertTrue(all(c[:2] == ("pane", "get") for c in self.calls))
        self.ask("send", text="echo test", **target)
        self.assertEqual(self.calls[-1], ("pane", "run", "w1:p1", "echo test"))
        self.ask("close", confirm="w1:p1", **target)
        self.assertEqual(self.calls[-1], ("pane", "close", "w1:p1"))

    def test_reparent_is_explicit_and_token_is_single_use(self):
        fork = s.new_link(self.parent, "fork", "first")
        s.save_link(fork)
        self.write_session(fork["child"])
        child = s.new_link(dict(fork["child"], link=fork), "independent", "second")
        s.save_link(child)
        self.write_session(child["child"])
        self.ask("tree")
        sid = child["child"]["id"]
        proposed = self.ask("reparent", id=sid, parent=self.parent["id"])
        self.assertEqual(s.load_links()[sid], child)
        self.ask("confirm", id=sid, token=proposed["token"])
        self.assertEqual(s.load_links()[sid]["parent"], child["main"])
        self.ask("tree")
        with self.assertRaises(s.SessionError):
            self.ask("confirm", id=sid, token=proposed["token"])

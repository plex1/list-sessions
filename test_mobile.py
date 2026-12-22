"""Exercise the SSH companion without a phone, a running Herdr server or real user files."""
import json
import os
from pathlib import Path
import runpy
from unittest.mock import patch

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

    def test_tabs_and_tree_no_desktop_focus(self):
        self.assertEqual(self.ask("workspaces")["spaces"][0]["name"], "Dev")
        self.assertEqual(self.ask("tabs")["tabs"][0]["panes"][0]["session"], self.parent["id"])
        rows = self.ask("tree")["rows"]
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["status"], "Idle")
        self.assertNotIn("dialogue", rows[0])
        self.assertEqual(self.ask("launch", id=self.parent["id"], action="resume")["pane"], "w1:p1")
        self.assertFalse(any("focus" in c or "create" in c for c in self.calls))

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

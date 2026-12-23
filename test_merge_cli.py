"""Exercise agent-driven merges against disposable checkouts and synthetic transcripts."""
import io
import json
import os
import subprocess
import uuid
from contextlib import redirect_stdout, redirect_stderr
from pathlib import Path
from unittest.mock import patch

import test_list_sessions as base
from test_agents import write_codex
from test_herdr import pane

s = base.sessions


class AgentMergeTests(base.GitFixture):
    create = base.GitTests.create

    def setUp(self):
        super().setUp()
        env = patch.dict(os.environ, HERDR_ENV="", CLAUDE_CODE_SESSION_ID=self.parent["id"],
                         CODEX_THREAD_ID="")
        env.start()
        self.addCleanup(env.stop)
        summary = patch.object(s, "agent_summary", return_value=base.HANDOVER)
        self.summary = summary.start()
        self.addCleanup(summary.stop)
        opened = patch.object(s, "open_agent", side_effect=AssertionError("recursive agent launch"))
        opened.start()
        self.addCleanup(opened.stop)

    def invoke(self, *args, error=None):
        output, errors = io.StringIO(), io.StringIO()
        with redirect_stdout(output), redirect_stderr(errors):
            code = s.main([*args, "--json"])
        if error:
            self.assertEqual(code, 1, output.getvalue())
            self.assertIn(error, errors.getvalue())
            return
        self.assertEqual(code, 0, errors.getvalue())
        return json.loads(output.getvalue())

    def change(self, link, filename="readme", text="new\n"):
        path = Path(link["worktree"])
        (path / filename).write_text(text)
        s.git(path, "commit", "-qam", "change")
        return s.git(path, "rev-parse", "HEAD")

    def test_prepare_review_apply_and_verify(self):
        link = self.create(self.parent, "branch", "opwidth")
        tip = self.change(link)
        self.assertEqual(self.invoke("children")["children"][0]["id"], link["child"]["id"])
        plan = self.invoke("merge", "opwidth", "--preview")
        self.assertEqual(plan["tip"], tip)
        self.assertIn("--no-ff", plan["command"])
        self.summary.assert_not_called()
        self.assertFalse((s.state_dir() / "merges").exists())
        review = self.invoke("merge", "opwidth")
        self.assertEqual(review["handover"], base.HANDOVER)
        self.assertTrue(self.summary.call_args.kwargs["temporary"])
        self.assertEqual(s.git(self.repo, "rev-parse", "HEAD"), plan["target_head"])
        token = review["token"]
        self.invoke("merge", "opwidth", "--verify", token, error="incomplete")
        self.invoke("merge", "opwidth", "--apply", "wrong", error="stale")
        self.invoke("merge", "opwidth", "--apply", token)
        self.assertEqual((self.repo / "readme").read_text(), "new\n")
        self.assertNotIn("last_merge", s.load_links()[link["child"]["id"]])
        self.invoke("merge", "opwidth", "--apply", token, error="changed")
        self.invoke("merge", "opwidth", "--verify", token)
        self.assertIn("merged " + tip[:8], s.tree_row(self.rows()[1], 80))
        self.invoke("merge", "opwidth", "--verify", token, error="stale")
        self.assertIsNone(self.invoke("merge", "opwidth")["command"])

    def test_subtree_merge_and_nested_parent(self):
        outer = self.create(self.parent, "subtree", "lib", "src/lib")
        inner = self.create(dict(outer["child"], link=outer), "branch", "inside")
        self.change(inner, "code")
        self.invoke("merge", "inside", "--preview", error="direct child")
        with patch.dict(os.environ, CLAUDE_CODE_SESSION_ID=outer["child"]["id"]):
            review = self.invoke("merge", "inside")
            self.assertEqual(review["main"]["id"], self.parent["id"])
            for action in ("--apply", "--verify"):
                self.invoke("merge", "inside", action, review["token"])
        review = self.invoke("merge", "lib")
        self.assertIn("subtree merge", review["command"])
        for action in ("--apply", "--verify"):
            self.invoke("merge", "lib", action, review["token"])
        self.assertEqual((self.repo / "src/lib/code").read_text(), "new\n")
        self.assertFalse((self.repo / "code").exists())

    def test_stale_plan_dirty_checkout_and_reparent(self):
        link = self.create(self.parent, "branch", "child")
        self.change(link)
        token = self.invoke("merge", "child")["token"]
        self.change(link, text="second change")
        self.invoke("merge", "child", "--apply", token, error="changed")
        token = self.invoke("merge", "child")["token"]
        (self.repo / "readme").write_text("parent")
        self.invoke("merge", "child", "--apply", token, error="Commit or set aside")
        s.git(self.repo, "commit", "-qam", "parent update")
        self.invoke("merge", "child", "--apply", token, error="changed")
        s.save_link(dict(link, parent=dict(self.parent, id=str(uuid.uuid4()))))
        self.invoke("merge", "child", "--apply", token, error="direct child")
        self.assertEqual((self.repo / "readme").read_text(), "parent")

    def test_conflict_then_manual_resolution_and_verify(self):
        link = self.create(self.parent, "branch", "conflict")
        self.change(link)
        (self.repo / "readme").write_text("parent")
        s.git(self.repo, "commit", "-qam", "parent")
        token = self.invoke("merge", "conflict")["token"]
        self.invoke("merge", "conflict", "--apply", token, error="Git stopped")
        self.assertNotIn("last_merge", s.load_links()[link["child"]["id"]])
        (self.repo / "readme").write_text("resolved")
        s.git(self.repo, "commit", "-qam", "resolved")
        self.invoke("merge", "conflict", "--verify", token)

    def test_no_guessing_parent_or_child(self):
        links = [s.new_link(self.parent, kind, "review") for kind in ("fork", "independent")]
        for link in links:
            s.save_link(link)
        self.invoke("merge", "review", error="unique")
        self.invoke("merge", links[0]["child"]["id"], error="Start the child")
        self.invoke("children", "--parent", str(uuid.uuid4()), error="does not match")
        self.summary.assert_not_called()
        self.write_session(links[0]["child"])
        with patch.dict(os.environ, CLAUDE_CODE_SESSION_ID=""):
            self.invoke("children", error="Cannot identify")
            review = self.invoke("merge", links[0]["child"]["id"], "--parent", self.parent["id"])
            self.assertIsNone(review["token"])
            self.assertEqual(review["handover"], base.HANDOVER)

    def test_herdr_working_parent_can_merge_only_idle_child(self):
        link = s.new_link(self.parent, "independent", "review")
        s.save_link(link)
        self.write_session(link["child"])
        panes = [pane(1, self.parent, "working"), pane(2, link["child"], "blocked")]
        with patch.dict(os.environ, CLAUDE_CODE_SESSION_ID="", HERDR_ENV="1", HERDR_PANE_ID="w1:p1",
                        HERDR_WORKSPACE_ID="w1", HERDR_TAB_ID="w1:t1"), \
             patch.object(s, "herdr", return_value=dict(panes=panes)) as api:
            self.assertEqual(self.invoke("children")["children"][0]["status"], "Blocked")
            self.invoke("merge", "review", error="idle")
            panes[1]["agent_status"] = "working"
            self.invoke("merge", "review", error="idle")
            self.summary.assert_not_called()
            panes[1]["agent_status"] = "idle"
            self.assertEqual(self.invoke("merge", "review")["stage"], "review")
            self.assertTrue(all(c.args == ("pane", "list") for c in api.call_args_list))

    def test_cross_agent_withholds_handover_until_shared(self):
        codex = write_codex(self.repo)
        link = s.new_link(dict(codex, child_agent="claude"), "independent", "report")
        s.save_link(link)
        self.write_session(link["child"])
        with patch.dict(os.environ, CLAUDE_CODE_SESSION_ID="", CODEX_THREAD_ID=codex["id"]):
            data = self.invoke("merge", "report")
            self.assertEqual(data["stage"], "approval")
            self.assertNotIn(base.HANDOVER, str(data))
            path = Path(data["report"])
            self.assertEqual(path.read_text(), base.HANDOVER)
            self.assertEqual(path.stat().st_mode & 0o777, 0o600)
            self.invoke("merge", "report", "--apply", data["token"], error="approve")
            result = self.invoke("merge", "report", "--share", data["token"])
            self.assertEqual(result["handover"], base.HANDOVER)
            self.assertFalse(path.exists())
            self.invoke("merge", "report", "--share", data["token"], error="stale")
            pending = self.invoke("merge", "report")
            self.invoke("merge", "report", "--cancel", pending["token"])
            self.assertFalse(path.exists())
            self.invoke("merge", "report", "--share", pending["token"], error="stale")

    def test_plan_changes_during_handover(self):
        link = self.create(self.parent, "branch", "moving")
        self.change(link)
        def change_during_summary(*args, **kwargs):
            self.change(link, text="changed during handover")
            return base.HANDOVER
        self.summary.side_effect = change_during_summary
        self.invoke("merge", "moving", error="changed during handover")
        self.assertFalse((s.state_dir() / "merges" / link["child"]["id"]).exists())

    def test_cli_across_processes_with_temporary_child(self):
        link = self.create(self.parent, "branch", "feature")
        tip = self.change(link)
        # This stand-in only answers a tool-free temporary child handover.
        stub = self.repo.parent / "claude"
        stub.write_text("""#!/usr/bin/env python3
import os, sys
args = sys.argv[1:]
assert args[args.index("--resume") + 1] == os.environ["EXPECTED_CHILD"]
assert "--fork-session" in args and "--no-session-persistence" in args
assert args[args.index("--tools") + 1] == ""
print('{"subtype":"success","result":"Feature tested"}')
""")
        stub.chmod(0o700)
        env = dict(os.environ, PATH=str(stub.parent) + os.pathsep + os.environ["PATH"],
                   CLAUDE_CONFIG_DIR=str(s.ROOT.parent), CODEX_HOME=str(s.CODEX_HOME),
                   EXPECTED_CHILD=link["child"]["id"])
        def cli(*args):
            return subprocess.check_output([s.__file__, "merge", "feature", *args], cwd=stub.parent,
                                           text=True, env=env)
        self.assertIn(tip, cli("--preview"))
        data = json.loads(cli("--json"))
        self.assertEqual(data["handover"], "Feature tested")
        self.assertIn("--verify", cli("--apply", data["token"]))
        self.assertIn("Verified", cli("--verify", data["token"]))
        self.assertEqual(s.load_links()[link["child"]["id"]]["last_merge"], tip)

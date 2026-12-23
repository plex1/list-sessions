"""Offline Herdr protocol and plain terminal regression tests."""
import curses
import json
import os
import shlex
import threading
import uuid
from pathlib import Path
from unittest.mock import Mock, patch

import test_list_sessions as base

sessions = base.sessions


def pane(number, ref=None, status="unknown"):
    data = dict(workspace_id="w1", tab_id=f"w1:t{number}", pane_id=f"w1:p{number}",
                terminal_id=f"term_{number}", agent_status=status)
    if ref:
        agent = sessions.owner(ref)
        data.update(agent=agent, agent_session=dict(agent=agent, kind="id", value=ref["id"]))
    return data


class HerdrTests(base.SessionFixture):
    def setUp(self):
        super().setUp()
        env = patch.dict(os.environ, HERDR_ENV="1", HERDR_PANE_ID="w1:p1",
                         HERDR_WORKSPACE_ID="w1", HERDR_TAB_ID="w1:t1")
        env.start()
        self.addCleanup(env.stop)
        self.panes = [pane(1)]
        self.calls = []
        self.label = "custom"

        def cli(*args, **kwargs):
            self.calls.append(args)
            if args[:2] == ("pane", "list"):
                return dict(panes=self.panes)
            if args[:2] == ("tab", "create"):
                self.panes.append(pane(2))
                return dict(root_pane=self.panes[-1])
            if args[:2] == ("tab", "get"):
                return dict(tab=dict(label=self.label))
            return {}

        api = patch.object(sessions, "herdr", side_effect=cli)
        self.api = api.start()
        self.addCleanup(api.stop)

    def test_plain_terminal_missing_binary_and_unavailable_server(self):
        row = self.rows()[0]
        with patch.object(sessions, "open_agent") as opened, \
                patch.object(sessions, "run_interactive", return_value=("resume", row)) as ui, \
                patch("sys.stdin.isatty", return_value=True), patch("sys.stdout.isatty", return_value=True), \
                patch("shutil.which", return_value=None) as binary:
            for inside, executable, args in (("1", None, ["-ai"]), ("", "herdr", ["-ai"]),
                                            ("1", "herdr", ["-ai", "--no-herdr"]),
                                            ("1", "herdr", ["-ai"])):
                os.environ["HERDR_ENV"] = inside
                binary.return_value = executable
                self.api.side_effect = sessions.SessionError("socket unavailable")
                self.assertEqual(sessions.main(args), 0)
                self.assertIsNone(ui.call_args.kwargs["tabs"])
                self.assertEqual(opened.call_args.args[0]["id"], self.parent["id"])
            self.assertEqual(opened.call_count, 4)
            self.api.assert_called_once_with("pane", "list")

    def test_focus_only_matches_agent_and_session(self):
        self.panes.extend([pane(2, dict(self.parent, agent="codex"), "working"),
                           pane(3, self.parent, "idle")])
        tabs = sessions.Herdr()
        self.assertEqual(tabs.status(self.parent), "Idle")
        self.assertEqual(tabs.status(dict(self.parent, agent="codex")), "Working")
        tabs.dispatch("resume", self.parent)
        self.assertEqual(self.calls[-1], ("agent", "focus", "w1:p3"))
        self.assertFalse(any(c[:2] == ("tab", "create") for c in self.calls))

    def waiting_pair(self):
        parent = sessions.new_link(self.parent, "fork", "to_mlir")
        sessions.save_link(parent)
        self.write_session(parent["child"])
        child = sessions.new_link(dict(parent["child"], link=parent, child_agent="codex"),
                                  "independent", "review")
        sessions.save_link(child)
        self.panes[:] = [pane(1, child["child"], "idle"), pane(2, parent["child"], "working"),
                         pane(3, self.parent, "idle")]
        tabs = sessions.Herdr(include_current=True)
        return tabs, dict(caller=sessions.wait_endpoint(tabs, tabs.current_key),
                          target=sessions.wait_target(tabs, "parent"))

    def test_wait_resolves_parent_main_and_explicit_session(self):
        tabs, job = self.waiting_pair()
        for selector in ("to_mlir", "w1:p2", job["target"]["id"], sessions.short_id(job["target"])):
            self.assertEqual(sessions.wait_target(tabs, selector), job["target"])
        self.assertEqual(sessions.wait_target(tabs, "main")["id"], self.parent["id"])
        with self.assertRaisesRegex(sessions.SessionError, "itself"):
            sessions.wait_target(tabs, "review")
        with self.assertRaises(sessions.SessionError):
            sessions.wait_target(tabs, "missing")
        self.panes.append(dict(self.panes[1], pane_id="w1:p4", terminal_id="term_4"))
        tabs.poll()
        with self.assertRaisesRegex(sessions.SessionError, "multiple"):
            sessions.wait_target(tabs, "parent")

    def test_reparent_respects_active_turns_and_old_launchers(self):
        tabs, job = self.waiting_pair()
        link = sessions.load_links()[job["caller"]["id"]]
        with self.assertRaisesRegex(sessions.SessionError, "transcripts"):
            sessions.reparent_plan(link, self.parent, tabs)
        from test_agents import write_codex
        write_codex(self.repo, sid=link["child"]["id"])
        with self.assertRaisesRegex(sessions.SessionError, "finish their turns"):
            sessions.reparent_plan(link, self.parent, tabs)
        self.panes[1]["agent_status"] = "idle"
        marker = sessions.tab_state("term_1")
        marker.parent.mkdir(parents=True)
        marker.write_text(json.dumps(dict(pid=os.getpid(), agent="codex", id=link["child"]["id"])))
        with self.assertRaisesRegex(sessions.SessionError, "old launcher"):
            sessions.reparent_plan(link, self.parent, tabs)
        tabs.track(link["child"])
        with patch.object(sessions, "git") as git:
            preview = sessions.reparent_plan(link, self.parent, tabs)
            self.assertTrue(sessions.cross_agent(preview[0]))
            sessions.apply_reparent(link, preview, tabs)
            git.assert_not_called()
        self.assertEqual(sessions.wait_target(tabs, "parent")["id"], self.parent["id"])
        self.assertNotEqual(job["target"]["id"], self.parent["id"])
        self.assertFalse(any("prompt" in call for call in self.calls))

    def test_wait_uses_tree_status_and_waits_for_both_agents(self):
        tabs, job = self.waiting_pair()
        with patch.object(tabs, "status", wraps=tabs.status) as status:
            self.assertEqual(sessions.wait_ready(tabs, job, None, 0), (None, False))
            status.assert_called_once_with(job["target"])
        self.panes[1]["agent_status"] = "idle"
        self.assertEqual(sessions.wait_ready(tabs, job, None, 1), (1, False))
        for state in ("working", "unknown", "blocked"):
            self.panes[1]["agent_status"] = state
            self.assertEqual(sessions.wait_ready(tabs, job, 1, 8), (None, False))
        self.panes[1]["agent_status"] = "done"
        self.panes[0]["agent_status"] = "working"
        self.assertEqual(sessions.wait_ready(tabs, job, 8, 14), (8, False))
        self.panes[0]["agent_status"] = "idle"
        self.assertEqual(sessions.wait_ready(tabs, job, 8, 15), (8, True))

    def test_wait_stops_when_either_session_is_replaced(self):
        for index in (0, 1):
            tabs, job = self.waiting_pair()
            self.panes[index]["agent_session"]["value"] = str(uuid.uuid4())
            tabs.poll()
            with self.assertRaises(sessions.SessionError):
                sessions.wait_ready(tabs, job, 0, 10)

    def test_background_wake_is_one_shot_and_only_targets_the_caller(self):
        tabs, _ = self.waiting_pair()
        self.panes[1]["agent_status"] = "idle"
        with patch("subprocess.Popen", return_value=Mock(pid=os.getpid())) as start:
            sessions.agent_wait(["--wait-for", "parent"])
            self.assertTrue(start.call_args.kwargs["start_new_session"])
            args = start.call_args.args[0][-3:]
            with self.assertRaisesRegex(sessions.SessionError, "Already waiting"):
                sessions.agent_wait(["--wait-for", "main"])
        with patch("time.monotonic", side_effect=[1, 8]), patch("time.sleep"):
            sessions.agent_wait(args)
            sessions.agent_wait(args)
        prompts = [call for call in self.calls if call[:2] == ("agent", "prompt")]
        self.assertEqual(prompts, [("agent", "prompt", tabs.pane, sessions.WAKE_MESSAGE)])
        self.assertFalse(any("focus" in call for call in self.calls))

    def test_cancelled_wait_cannot_deliver_or_override_replacement(self):
        self.waiting_pair()
        with patch("subprocess.Popen", return_value=Mock(pid=os.getpid())) as start:
            sessions.agent_wait(["--wait-for", "parent"])
            old = start.call_args.args[0][-3:]
            sessions.agent_wait(["--cancel-wait"])
            sessions.agent_wait(["--wait-for", "main"])
            sessions.agent_wait(old)
            with patch("builtins.print") as output:
                sessions.agent_wait(["--wait-status"])
                self.assertIn("waiting", output.call_args.args[0])
                self.assertIn("w1:p3", output.call_args.args[0])
        self.assertFalse(any("prompt" in call for call in self.calls))

    def test_wait_without_herdr_is_explicit_and_starts_nothing(self):
        with patch.dict(os.environ, HERDR_ENV=""), patch("subprocess.Popen") as start, \
                self.assertRaisesRegex(sessions.SessionError, "live Herdr"):
            sessions.agent_wait(["--wait-for", "parent"])
        start.assert_not_called()

    def test_claude_fork_id_mismatch_uses_foreground_session(self):
        child = sessions.new_link(self.parent, "fork", "to_mlir")["child"]
        self.write_session(child)
        reported = dict(child, id=str(uuid.uuid4()))
        self.panes.append(pane(2, reported, "working"))
        marker = sessions.tab_state("term_2")
        marker.parent.mkdir(parents=True)
        marker.write_text(json.dumps(dict(pid=os.getpid(), agent="claude", id=child["id"])))
        record = sessions.ROOT.parent / "sessions/1234.json"
        record.parent.mkdir()
        record.write_text(json.dumps(dict(pid=1234, sessionId=child["id"])))
        run = self.api.side_effect

        def cli(*args):
            if args[:2] == ("pane", "process-info"):
                self.assertEqual(args[2:], ("--pane", "w1:p2"))
                return dict(process_info=dict(pane_id="w1:p2", foreground_processes=[
                    dict(pid=os.getpid()), dict(pid=1234)]))
            return run(*args)

        self.api.side_effect = cli
        tabs = sessions.Herdr()
        self.assertEqual(tabs.status(child), "Working")
        self.assertEqual(tabs.status(reported), "Closed")
        tabs.dispatch("resume", child)
        self.assertEqual(self.calls[-1], ("agent", "focus", "w1:p2"))
        with self.assertRaisesRegex(sessions.SessionError, "not idle"):
            tabs.prompt_parent(child, "task")
        # A user may subsequently switch to another conversation in this tab.
        record.write_text(json.dumps(dict(pid=1234, sessionId=self.parent["id"])))
        tabs.poll()
        self.assertEqual(tabs.status(child), "Closed")
        self.assertEqual(tabs.status(self.parent), "Working")

    def test_unrecognized_herdr_id_needs_live_launcher_and_transcript(self):
        reported = dict(self.parent, id=str(uuid.uuid4()))
        self.panes.append(pane(2, reported, "working"))
        marker = sessions.tab_state("term_2")
        marker.parent.mkdir(parents=True)
        marker.write_text(json.dumps(dict(pid=os.getpid(), agent="claude", id=self.parent["id"])))
        tabs = sessions.Herdr()
        self.assertEqual(tabs.status(self.parent), "Working")
        with patch("os.kill", side_effect=ProcessLookupError):
            tabs.poll()
        self.assertEqual(tabs.status(self.parent), "Closed")
        self.write_session(reported)
        tabs.poll()
        self.assertEqual(tabs.status(reported), "Working")
        self.assertEqual(tabs.status(self.parent), "Closed")

    def test_job_is_bound_to_new_terminal_and_cleans_up(self):
        tabs = sessions.Herdr()
        tabs.dispatch("resume", self.rows()[0])
        create, run, focus = self.calls[-3:]
        self.assertIn("--no-focus", create)
        self.assertEqual(run[:3], ("pane", "run", "w1:p2"))
        self.assertNotIn("review changes", run[3])
        self.assertEqual(focus, ("tab", "focus", "w1:t2"))
        token = shlex.split(run[3])[-1]
        job = tabs.marker.parent / (token + ".job")
        self.assertEqual(job.stat().st_mode & 0o777, 0o600)
        self.assertNotIn("review changes", job.read_text())
        with self.assertRaises(sessions.SessionError):
            sessions.run_herdr_job(token)
        tabs.dispatch("resume", self.parent)
        self.assertEqual(self.calls[-1], focus)
        self.assertEqual(len(self.panes), 2)

        def open_session(ref):
            self.assertEqual(ref["id"], self.parent["id"])
            self.assertFalse(job.exists())
            self.assertEqual(sessions.tracked_key(self.panes[1]), sessions.session_key(ref))
            tabs.poll()
            self.assertEqual(tabs.status(ref), "Open")

        with patch.dict(os.environ, HERDR_PANE_ID="w1:p2", HERDR_TAB_ID="w1:t2"), \
                patch.object(sessions, "open_agent", side_effect=open_session) as opened:
            self.assertEqual(sessions.main(["--herdr-job", token]), 0)
            opened.assert_called_once()
        self.assertFalse(sessions.tab_state("term_2").exists())
        tabs.poll()
        self.assertEqual(tabs.status(self.parent), "Closed")

    def test_tab_creation_failure_never_runs_in_existing_pane(self):
        tabs = sessions.Herdr()
        self.api.side_effect = lambda *args: dict(panes=self.panes, root_pane=self.panes[0])
        with self.assertRaises(sessions.SessionError):
            tabs.dispatch("resume", self.parent)
        self.assertFalse(any(c.args[:2] == ("pane", "run") for c in self.api.call_args_list))

    def test_persistent_tree_refresh_and_quit(self):
        rows = self.rows()
        self.panes.append(pane(2, self.parent, "working"))
        tabs = sessions.Herdr()
        screen = Mock()
        screen.getmaxyx.return_value = (24, 105)
        screen.getch.side_effect = [ord("t"), ord("d"), 10, ord("r"), ord("q")]
        reload_rows = Mock(return_value=self.rows())
        with patch("sys.stdin.isatty", return_value=True), patch("sys.stdout.isatty", return_value=True), \
                patch.object(curses, "wrapper", lambda draw: draw(screen)), patch.object(curses, "curs_set"):
            self.assertIsNone(sessions.run_interactive(rows, tabs=tabs, reload_rows=reload_rows))
        self.assertIn(("agent", "focus", "w1:p2"), self.calls)
        self.assertTrue(reload_rows.called)
        drawn = [c.args[2] for c in screen.addstr.call_args_list]
        self.assertTrue(any("Working" in line and "○" in line for line in drawn))
        self.assertGreaterEqual(sum("📁" in line for line in drawn), 2)

    def test_picker_busy_handover_requires_one_explicit_confirmation_per_action(self):
        self.panes.append(pane(3, self.parent, "working"))
        screen = Mock()
        screen.getmaxyx.side_effect = lambda: (24, 40 if screen.getch.call_count < 2 else 100)
        # Cancel a branch, accept after a refresh timeout, then cancel a fork.
        screen.getch.side_effect = [*map(ord, "abnb"), -1, *map(ord, "yaf"), 10, ord("q")]
        with patch("sys.stdin.isatty", return_value=True), patch("sys.stdout.isatty", return_value=True), \
                patch.object(curses, "wrapper", lambda draw: draw(screen)), patch.object(curses, "curs_set"):
            sessions.run_interactive(self.rows(), tabs=sessions.Herdr())
        warnings = [c.args[2] for c in screen.addstr.call_args_list if "Source working" in c.args[2]]
        self.assertEqual(len(warnings), 3)
        self.assertIn("y continue · n cancel", warnings[0])
        self.assertIn(sessions.BUSY_WARNING, warnings[1])
        self.assertTrue(any(c.args[:2] == (22, 0) and sessions.BUSY_WARNING in c.args[2]
                            for c in screen.addstr.call_args_list))
        self.assertEqual([c[2] for c in self.calls if c[:2] == ("pane", "run")], ["w1:p2"])
        job, = (sessions.state_dir() / "herdr").glob("*.job")
        terminal, action, ref = json.loads(job.read_text())
        self.assertEqual((terminal, action, ref["child_agent"]), ("term_2", "branch", "codex"))
        self.assertNotIn("busy_source", ref)

    def test_busy_override_is_only_for_cross_agent_child_creation(self):
        link = sessions.new_link(self.parent, "fork", "tests")
        self.panes.append(pane(3, link["child"], "blocked"))
        tabs = sessions.Herdr()
        confirm = Mock(return_value=True)
        row = dict(link["child"], link=link, child_agent="codex")
        with self.assertRaisesRegex(sessions.SessionError, "blocked"):
            tabs.dispatch("merge", row, confirm_busy=confirm)
        with self.assertRaisesRegex(sessions.SessionError, "cancelled"):
            tabs.dispatch("subtree", row)
        self.assertTrue(all(c == ("pane", "list") for c in self.calls))
        tabs.dispatch("fork", dict(row, child_agent="claude"), confirm_busy=confirm)
        tabs.dispatch("independent", row, confirm_busy=confirm)
        confirm.assert_not_called()
        for action in ("fork", "branch", "subtree"):
            tabs.dispatch(action, row, confirm_busy=confirm)
            confirm.assert_called_once_with("blocked")
            confirm.reset_mock()

    def test_busy_parent_never_receives_merge(self):
        self.panes.append(pane(2, self.parent, "working"))
        link = sessions.new_link(self.parent, "independent", "tests")
        tabs = sessions.Herdr()
        with self.assertRaisesRegex(sessions.SessionError, "not idle"):
            tabs.dispatch("merge", dict(link["child"], link=link))
        with self.assertRaises(sessions.SessionError):
            tabs.prompt_parent(self.parent, "task")
        self.assertTrue(all(c == ("pane", "list") for c in self.calls))

    def test_merge_tab_names_follow_the_immediate_parent(self):
        first = sessions.new_link(self.parent, "fork", "to_mlir")
        sessions.save_link(first)
        self.write_session(first["child"])
        child = sessions.new_link(self.rows()[1], "independent", "review")
        tabs = sessions.Herdr()
        self.assertEqual(sessions.merge_label(first), "Merge · to_mlir → main")
        tabs.dispatch("merge", dict(child["child"], link=child))
        self.assertIn("Merge · review → to_mlir", self.calls[-3])
        tabs.finish_merge_tab(child, resumed=True)
        self.assertFalse(any(c[:2] == ("tab", "rename") for c in self.calls))
        self.label = sessions.merge_label(child)
        tabs.finish_merge_tab(child, resumed=False)
        self.assertEqual(self.calls[-1], ("tab", "rename", tabs.tab, "Merged · review → to_mlir"))

    def test_reopened_parent_keeps_merge_label_until_idle_and_verified(self):
        link = sessions.new_link(self.parent, "fork", "to_mlir")
        self.label = sessions.merge_label(link)
        tabs = sessions.Herdr()
        tabs.marker.parent.mkdir(parents=True)
        tabs.MERGE_POLL_SECONDS = 0.01
        plan = sessions.MergePlan("child-tip", "parent-tip", "git merge")
        finished = threading.Event()
        run = self.api.side_effect
        states = iter(["working", "blocked", "idle", "idle"])

        def inspect(*args, **kwargs):
            if args[:2] == ("pane", "list"):
                self.panes[0] = pane(1, self.parent, next(states, "idle"))
            if args[:2] == ("tab", "rename"):
                finished.set()
            return run(*args, **kwargs)

        def interactive(*args):
            self.assertTrue(finished.wait(2))
            self.assertEqual(self.calls[-1], ("tab", "rename", tabs.tab, "Claude · main"))

        self.api.side_effect = inspect
        with patch.object(sessions, "open_agent", interactive), \
                patch.object(sessions, "verify_merge", side_effect=[sessions.SessionError("pending"), None]) as verify:
            self.assertTrue(tabs.resume_for_merge(link, plan, "task", []))
        self.assertEqual(verify.call_count, 2)
        verify.assert_called_with(link, plan.tip)
        self.assertEqual(sum(c[:2] == ("pane", "list") for c in self.calls), 5)
        self.assertEqual(sum(c[:2] == ("tab", "rename") for c in self.calls), 1)

    def test_idle_parent_handover_lives_through_prompt(self):
        self.panes.append(pane(2, self.parent, "idle"))
        link = sessions.new_link(self.parent, "independent", "review")
        sessions.save_link(link)
        self.write_session(link["child"])
        tabs = sessions.Herdr()
        run = self.api.side_effect
        reports = []

        def inspect(*args, **kwargs):
            if args[:2] == ("agent", "prompt"):
                self.assertEqual(args[2], "w1:p2")
                self.assertIn("--wait", args)
                self.assertNotIn(base.HANDOVER, args[3])
                report = Path(args[3].split("@", 1)[1].split(".md", 1)[0] + ".md")
                self.assertEqual(report.read_text(), base.HANDOVER)
                reports.append(report)
            return run(*args, **kwargs)

        self.api.side_effect = inspect
        with patch.object(sessions, "claude", return_value=base.CHILD_RESULT) as agent, \
                patch.object(sessions, "open_agent") as opened:
            sessions.merge_session(self.rows()[1], sessions.MergePlan(), worker=tabs)
        self.assertIn("--no-session-persistence", agent.call_args.args)
        self.assertIn(("agent", "focus", "w1:p2"), self.calls)
        opened.assert_not_called()
        self.assertEqual(len(reports), 1)
        self.assertFalse(reports[0].exists())

    def test_refresh_reads_only_changed_transcripts(self):
        with patch.object(sessions, "parse", wraps=sessions.parse) as parse:
            self.rows()
            self.rows()
            self.assertEqual(parse.call_count, 1)
            with sessions.transcript(self.parent).open("a") as log:
                print(json.dumps(dict(type="user", message=dict(content="new turn"))), file=log)
            self.assertEqual(self.rows()[0]["last_prompt"], "new turn")
            self.assertEqual(parse.call_count, 2)

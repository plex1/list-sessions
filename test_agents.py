"""Offline tests for Codex discovery and cross-agent session trees."""
import json
import os
import shlex
import shutil
import subprocess
import unittest
import uuid
from pathlib import Path
from unittest.mock import Mock, patch

import test_list_sessions as base

sessions = base.sessions


def write_codex(cwd, sid=None, *, source="cli", message="Review compiler"):
    sid = sid or str(uuid.uuid4())
    path = sessions.CODEX_HOME / "sessions/2026/01/01" / f"rollout-example-{sid}.jsonl"
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w") as stream:
        def emit(kind, **payload):
            stream.write(json.dumps(dict(type=kind, timestamp="2026-01-01T12:00:00Z",
                                         payload=payload)) + "\n")

        emit("session_meta", id=sid, cwd=str(cwd), source=source)
        emit("response_item", type="message", role="developer", content="private instructions")
        emit("response_item", type="message", role="user", content="<environment_context>hidden")
        emit("event_msg", type="user_message", message=message)
        emit("response_item", type="message", role="user",
             content=[dict(type="input_text", text=message)])
        emit("response_item", type="reasoning", content="private")
        emit("response_item", type="function_call_output", output="secret tool output")
        emit("response_item", type="message", role="assistant",
             content=[dict(type="output_text", text="verified")])
        stream.write("partial record")
    return dict(id=sid, cwd=str(cwd), project=sessions.encode(cwd), agent="codex")


class AgentTests(base.SessionFixture):
    def test_independent_key_defaults_and_switches_agent(self):
        import curses
        rows = self.rows()
        screen = Mock()
        screen.getmaxyx.return_value = (24, 80)
        screen.getch.side_effect = map(ord, "ntanNaN")
        with patch("sys.stdin.isatty", return_value=True), patch("sys.stdout.isatty", return_value=True), \
                patch.object(curses, "wrapper", lambda draw: draw(screen)), patch.object(curses, "curs_set"):
            for expected in ("claude", "codex"):
                action, row = sessions.run_interactive(rows)
                self.assertEqual(action, "independent")
                self.assertEqual(row["child_agent"], expected)
            for expected in ("claude", "codex"):
                action, row = sessions.run_interactive(rows)
                self.assertEqual(action, "independent+ids")
                self.assertEqual(row["child_agent"], expected)
        self.assertTrue(any("n independent" in call.args[2] for call in screen.addstr.call_args_list))

    def test_independent_claude_and_pending_retry_have_no_parent_context(self):
        codex = write_codex(self.repo)
        for parent in (self.parent, codex):
            with self.subTest(source=sessions.owner(parent)), \
                    patch.object(sessions, "require_destination"), patch.object(sessions, "git") as git, \
                    patch.object(sessions, "agent_summary") as summary, patch.object(sessions, "claude") as agent, \
                    patch("builtins.input", side_effect=["docs", "y"]):
                sessions.session_action("independent", dict(parent, child_agent="claude"))
                row = next(r for r in self.rows() if r.get("pending"))
                self.assertEqual(row["link"]["parent"]["id"], parent["id"])
                self.assertEqual(row["link"]["kind"], "independent")
                args = (str(self.repo), "--session-id", row["id"], "--name", "docs")
                agent.assert_called_once_with(*args)
                agent.reset_mock()
                sessions.session_action("resume", row)
                agent.assert_called_once_with(*args)
                self.write_session(row)
                self.assertEqual(sessions.merge_plan(row["link"]), sessions.MergePlan())
                git.assert_not_called()
                summary.assert_not_called()

    def test_independent_codex_uses_new_thread_even_for_same_agent(self):
        for parent in (self.parent, write_codex(self.repo)):
            child = write_codex(self.repo, message="independent task")
            with self.subTest(source=sessions.owner(parent)), patch.object(sessions, "require_destination"), \
                    patch.object(sessions, "agent_summary") as summary, patch.object(sessions, "open_agent") as opened, \
                    patch.object(sessions, "codex_turn", return_value=(child["id"], "Ready")) as turn, \
                    patch("builtins.input", side_effect=["tests", "y"]):
                sessions.session_action("independent", dict(parent, child_agent="codex"))
                summary.assert_not_called()
                self.assertEqual(turn.call_count, 1)
                self.assertIsNone(turn.call_args.kwargs.get("fork"))
                self.assertEqual(turn.call_args.args[1], "Please say 'Ready' and wait for my first task.")
                self.assertNotIn(parent["id"], turn.call_args.args[1])
                self.assertNotIn("Review compiler", turn.call_args.args[1])
                opened.assert_called_once_with(child)
                row = next(r for r in self.rows() if r["id"] == child["id"])
                self.assertEqual(row["depth"], 1)
                self.assertEqual(row["link"]["main"]["id"], parent["id"])
                self.assertIn("tests [independent]", sessions.tree_row(row, 80))
                self.assertIn("conversation only", dict(sessions.preview_fields(row))["Merge into"])

    def test_independent_with_ids_uses_metadata_only_for_both_agents(self):
        first = sessions.new_link(dict(self.parent, child_agent="codex"), "fork", "translator")
        sessions.save_link(first)
        write_codex(self.repo, sid=first["child"]["id"], message="secret parent objective")
        parent = self.rows()[1]
        codex = write_codex(self.repo)
        for agent in ("claude", "codex"):
            with self.subTest(agent=agent), patch.object(sessions, "require_destination"), \
                    patch.object(sessions, "agent_summary") as summary, patch.object(sessions, "claude") as claude, \
                    patch.object(sessions, "codex_turn", return_value=(codex["id"], "Ready")) as turn, \
                    patch.object(sessions, "open_agent"), patch("builtins.input", side_effect=["check", "y"]):
                sessions.session_action("independent+ids", dict(parent, child_agent=agent))
                summary.assert_not_called()
                if agent == "claude":
                    turn.assert_not_called()
                    args = claude.call_args.args
                    self.assertEqual(args[1], "--session-id")
                    self.assertEqual(args[3:6], ("--name", "check", "--"))
                    self.assertNotIn("--resume", args)
                    sid, intro = args[2], args[-1]
                else:
                    claude.assert_not_called()
                    self.assertIsNone(turn.call_args.kwargs["fork"])
                    sid, intro = codex["id"], turn.call_args.args[1]
                self.assertIn("named check", intro)
                self.assertIn("Immediate parent: Codex " + parent["id"], intro)
                self.assertIn("Main session: Claude " + self.parent["id"], intro)
                self.assertIn("list-sessions --wait-for parent", intro)
                for private in ("secret parent objective", "review changes", ".jsonl", "Do not use tools"):
                    self.assertNotIn(private, intro)
                row = next(r for r in self.rows() if r["id"] == sid)
                self.assertIn("[independent+ids]", sessions.tree_row(row, 90))
                self.assertEqual(sessions.merge_plan(row["link"]), sessions.MergePlan())
                if agent == "claude":
                    self.assertTrue(row["pending"])
                    sessions.session_action("resume", row)
                    self.assertEqual(claude.call_args.args, args)

    def test_setup_messages_are_excluded_from_titles_previews_and_stats(self):
        for kind in sessions.INDEPENDENT_KINDS:
            intro = sessions.independent_intro(sessions.new_link(self.parent, kind, "review"))
            ref = write_codex(self.repo, message=intro)
            path = sessions.transcript(ref)
            meta = sessions.parse_codex(ref["id"], str(self.repo), path, None, 12)
            self.assertEqual(meta["prompts"], [])
            self.assertEqual(meta["title"], "(no text)")
            self.assertFalse(sessions.scan_activity(path, "codex", ref["id"], str(self.repo))["prompts"])

    def test_independent_merge_uses_immediate_parent_and_no_git(self):
        first = sessions.new_link(self.parent, "fork", "translator")
        self.write_session(first["child"])
        sessions.save_link(first)
        parent = self.rows()[1]
        link = sessions.new_link(dict(parent, child_agent="codex"), "independent", "tests")
        write_codex(self.repo, sid=link["child"]["id"])
        sessions.save_link(link)
        row = self.rows()[2]
        self.assertEqual(row["link"]["main"]["id"], self.parent["id"])
        with patch.object(sessions, "require_destination"), patch.object(sessions, "git") as git, \
                patch.object(sessions, "agent_summary", return_value="findings") as summary, \
                patch.object(sessions, "open_agent") as opened, patch("builtins.input", side_effect=["y", "y"]):
            sessions.session_action("merge", row)
        git.assert_not_called()
        self.assertEqual(summary.call_args.args[0]["id"], row["id"])
        self.assertNotIn(parent["id"], summary.call_args.args[1])
        self.assertEqual(opened.call_args.args[0]["id"], parent["id"])
        self.assertIn("Conversation only", opened.call_args.args[1])

    def test_independent_cancel_creates_nothing(self):
        with patch("builtins.input", side_effect=["docs", ""]), patch.object(sessions, "launch_child") as launch:
            sessions.session_action("independent", self.parent)
        launch.assert_not_called()
        self.assertFalse(sessions.load_links())

    def test_matching_ids_keep_distinct_owners(self):
        write_codex(self.repo, sid=self.parent["id"])
        rows = self.rows()
        self.assertEqual(len(rows), 2)
        self.assertEqual({sessions.owner(row) for row in rows}, {"claude", "codex"})

    def test_codex_visits_use_structured_workdir(self):
        workspace = self.repo.parent
        ref = write_codex(workspace, message="Review " + str(self.repo))
        path = sessions.transcript(ref)
        row = sessions.parse_codex(ref["id"], str(workspace), path, None, 12)
        self.assertFalse(sessions.visited_repo(row, self.repo))
        payload = dict(type="function_call", name="exec_command",
                       arguments=json.dumps(dict(workdir=str(self.repo), cmd="pwd")))
        with path.open("a") as stream:
            stream.write("\n" + json.dumps(dict(type="response_item", payload=payload)) + "\n")
        rows = sessions.interactive_rows([sessions.ROOT / sessions.encode(self.repo)],
                                         local_dir=self.repo, repo=self.repo)
        self.assertEqual(rows[1]["preferred_repo"], self.repo)
        self.assertEqual(rows[1]["cwd"], str(workspace))

    def test_mixed_session_list_and_codex_only_install(self):
        ref = write_codex(self.repo)
        write_codex(self.repo, source={"subagent": {"name": "internal"}})
        index = sessions.CODEX_HOME / "session_index.jsonl"
        index.write_text(json.dumps(dict(id=ref["id"], thread_name="Backend review")) + "\n")
        rows = self.rows()
        self.assertEqual({sessions.owner(r) for r in rows}, {"claude", "codex"})
        self.assertEqual(len(rows), 2)
        row = next(r for r in rows if r["id"] == ref["id"])
        self.assertEqual(row["title"], "Backend review")
        self.assertEqual(row["prompts"], ["Review compiler"])
        self.assertEqual(row["dialogue"], [("user", "Review compiler"), ("assistant", "verified")])
        with patch.object(sessions, "ROOT", self.repo / "missing/projects"), \
                patch.object(sessions, "run_interactive", return_value=("print", row)), \
                patch("builtins.print") as output:
            self.assertEqual(sessions.main(["-ai"]), 0)
            self.assertEqual(shlex.split(output.call_args.args[0])[-5:],
                             ["codex", "resume", "-C", str(self.repo), ref["id"]])
            self.assertEqual(sessions.main(["-a"]), 0)
            self.assertTrue(any("Codex" in str(c) for c in output.call_args_list))

    def test_agent_toggle_uses_highlighted_session(self):
        import curses
        write_codex(self.repo)
        rows = self.rows()
        screen = Mock()
        screen.getmaxyx.return_value = (24, 100)
        screen.getch.side_effect = [ord("t"), ord("a"), ord("b"), ord("a"), ord("j"), ord("f")]
        with patch("sys.stdin.isatty", return_value=True), patch("sys.stdout.isatty", return_value=True), \
                patch.object(curses, "wrapper", lambda draw: draw(screen)), patch.object(curses, "curs_set"):
            action, row = sessions.run_interactive(rows)
            self.assertEqual(action, "branch")
            self.assertNotEqual(sessions.owner(row), row["child_agent"])
            action, row = sessions.run_interactive(rows)
            self.assertEqual(action, "fork")
            self.assertEqual(row["child_agent"], sessions.owner(rows[1]))

    def test_codex_native_fork_uses_only_returned_thread_id(self):
        parent = write_codex(self.repo)
        link = sessions.new_link(parent, "fork", "experiment")
        sessions.save_link(link)
        child = write_codex(self.repo)
        write_codex(self.repo, message="unrelated concurrent session")
        with patch.object(sessions, "codex_turn", return_value=(child["id"], "ok")) as turn, \
                patch.object(sessions, "open_agent") as opened:
            sessions.launch_fork(link)
        self.assertEqual(turn.call_args.kwargs["fork"], parent["id"])
        opened.assert_called_once_with(child)
        self.assertEqual(list(sessions.load_links()), [child["id"]])

    def test_bad_codex_results_stop(self):
        for data in (b"invalid", b"", b'{"type":"turn.failed"}', b'{"type":"turn.completed"}'):
            with self.subTest(data=data), patch("subprocess.run", return_value=Mock(
                    stdout=data, returncode=0)), self.assertRaises(sessions.SessionError):
                sessions.codex_turn(self.repo, "test")

    def test_codex_herdr_launch_preserves_subcommands_and_session_id(self):
        ref = write_codex(self.repo)
        with patch.dict(os.environ, HERDR_ENV="1"), \
                patch.object(sessions, "herdr_codex_args", return_value=["--no-daemon"]), \
                patch("subprocess.run", return_value=Mock(returncode=0)) as proc:
            for action in ("resume", "fork"):
                sessions.open_agent(ref, fork=action == "fork")
                self.assertEqual(proc.call_args.args[0],
                                 ["codex", "--no-daemon", action, "-C", ref["cwd"], ref["id"]])
            sessions.open_agent(ref, fresh=True)
            self.assertEqual(proc.call_args.args[0], ["codex", "--no-daemon", "-C", ref["cwd"]])

    def test_codex_json_transport_and_resume(self):
        ref = write_codex(self.repo)
        sid = str(uuid.uuid4())
        result = "\n".join(json.dumps(obj) for obj in (
            dict(type="thread.started", thread_id=sid),
            dict(type="item.completed", item=dict(type="agent_message", text="answer")),
            dict(type="turn.completed"))).encode()
        with patch("subprocess.run", return_value=Mock(stdout=result, returncode=0)) as proc:
            self.assertEqual(sessions.agent_summary(ref, "private prompt"), "answer")
            cmd = proc.call_args.args[0]
            self.assertIn("--ephemeral", cmd)
            self.assertIn("read-only", cmd)
            self.assertIn("fork", cmd)
            self.assertIn(ref["id"], cmd)
            self.assertNotIn("private prompt", cmd)
            self.assertEqual(proc.call_args.kwargs["input"], b"private prompt")
            sessions.session_action("resume", ref)
            self.assertEqual(proc.call_args.args[0], ["codex", "resume", "-C", ref["cwd"], ref["id"]])

    def test_declined_transfer_creates_no_link_or_target(self):
        with patch("builtins.input", side_effect=["review", "y", "n"]), \
                patch.object(sessions, "require_destination"), \
                patch.object(sessions, "claude", return_value=base.CHILD_RESULT), \
                patch.object(sessions, "codex_turn") as turn:
            sessions.session_action("fork", dict(self.parent, child_agent="codex"))
        turn.assert_not_called()
        self.assertEqual(sessions.load_links(), {})

    def test_missing_destination_stops_before_handover(self):
        with patch("builtins.input", side_effect=["review", "y"]), \
                patch("shutil.which", return_value=None), patch.object(sessions, "agent_summary") as summary, \
                self.assertRaisesRegex(sessions.SessionError, "codex on PATH"):
            sessions.session_action("fork", dict(self.parent, child_agent="codex"))
        summary.assert_not_called()

    def test_legacy_claude_link(self):
        link = sessions.new_link(self.parent, "fork", "old")
        for k in ("parent", "main", "child"):
            link[k].pop("agent", None)
        sessions.save_link(link)
        self.write_session(link["child"])
        self.assertEqual(sessions.owner(self.rows()[1]["link"]["child"]), "claude")


@unittest.skipUnless(shutil.which("git"), "Git required")
class MixedGitTests(base.GitFixture):
    def setUp(self):
        super().setUp()
        available = patch.object(sessions, "require_destination")
        available.start()
        self.addCleanup(available.stop)

    def test_codex_approves_in_place_switch_before_the_helper_runs(self):
        sessions.git(self.repo, "checkout", "--detach")
        parent = write_codex(self.repo)
        with patch("builtins.input", side_effect=["y", ""]):
            link = sessions.new_link(parent, "branch", "implementation", choose_target=sessions.choose_integration)
        with patch.object(sessions, "codex_turn", return_value=("temporary", "STOP")), \
                self.assertRaisesRegex(sessions.SessionError, "did not approve"):
            sessions.setup_worktree(link)
        self.assertEqual(sessions.git(self.repo, "branch", "--show-current"), "")
        self.assertFalse(Path(link["worktree"]).exists())
        with patch.object(sessions, "codex_turn", return_value=("temporary", "APPROVE")) as reviewer:
            sessions.setup_worktree(link)
        self.assertIn("git switch -c sessions/main", reviewer.call_args.args[1])
        self.assertEqual(sessions.git(self.repo, "branch", "--show-current"), "sessions/main")
        self.assertEqual(sessions.git(link["worktree"], "branch", "--show-current"), "sessions/implementation")

    def test_nearby_codex_threads_have_separate_detached_targets(self):
        sessions.git(self.repo, "checkout", "-q", "--detach")
        prefix = "019ac156-0000-7000-8000-"
        first = write_codex(self.repo, sid=prefix + "000000000001")
        second = write_codex(self.repo, sid=prefix + "000000000002")
        self.assertNotEqual(sessions.short_id(first), sessions.short_id(second))
        a = sessions.new_link(first, "branch", "first")
        b = sessions.new_link(second, "branch", "second")
        self.assertNotEqual(a["target"], b["target"])
        self.assertNotEqual(a["repo"], b["repo"])

    def test_codex_reviews_local_exclusion_before_internal_setup(self):
        parent = write_codex(self.repo)
        exclude = self.repo / ".git/info/exclude"
        before = exclude.read_bytes()
        with patch("builtins.input", return_value="i"):
            link = sessions.new_link(parent, "branch", "one", choose_location=sessions.choose_worktree)
        with patch.object(sessions, "codex_turn", return_value=("temporary", "STOP")) as reviewer, \
                self.assertRaisesRegex(sessions.SessionError, "did not approve"):
            sessions.setup_worktree(link)
        self.assertIn("/.worktrees/one/", reviewer.call_args.args[1])
        self.assertEqual(exclude.read_bytes(), before)
        with patch.object(sessions, "codex_turn", return_value=("temporary", "APPROVE")):
            sessions.setup_worktree(link)
        self.assertIn("/.worktrees/one/", exclude.read_text())
        self.assertEqual(sessions.git(self.repo, "status", "--porcelain"), "")

    def test_declining_preview_skips_worktree(self):
        with patch("builtins.input", side_effect=["", "not-created", "", "y", ""]), \
                patch.object(sessions, "claude", return_value=base.CHILD_RESULT), \
                patch.object(sessions, "setup_worktree") as setup, \
                patch.object(sessions, "codex_turn") as turn:
            sessions.session_action("branch", dict(self.parent, child_agent="codex"))
        setup.assert_not_called()
        turn.assert_not_called()
        self.assertEqual(sessions.load_links(), {})

    def exercise(self, source, target, kind):
        parent = write_codex(self.repo) if source == "codex" else self.parent
        args = ["", "translation"] + (["src/lib"] if kind == "subtree" else []) + ["", "y", "y"]
        active = {}
        transfer = "handover text agreed for transfer"
        def codex(cwd, prompt, *, fork=None, temporary=False):
            if temporary:
                if fork:
                    self.assertIn(fork, [parent["id"], active.get("id")])
                    return str(uuid.uuid4()), transfer
                return str(uuid.uuid4()), "APPROVE"
            self.assertIsNone(fork)
            self.assertIn(transfer, prompt)
            self.assertNotIn(str(sessions.transcript(parent)), prompt)
            active.update(write_codex(cwd))
            return active["id"], "ready"

        def claude(cwd, *args, batch=False, capture=False, prompt=None):
            if prompt:
                self.assertIn(transfer, prompt)
                self.assertNotIn(transfer, args)
                self.assertNotIn(str(sessions.transcript(parent)), prompt)
                self.assertNotIn("--resume", args)
                active.update(cwd=str(cwd), id=args[args.index("--session-id") + 1],
                              agent="claude", project=sessions.encode(cwd))
                self.write_session(active)
            elif not capture:
                return self.agent(cwd, *args, batch=batch)
            return json.dumps(dict(subtype="success", result=transfer))

        def integrate(ref, prompt, directories, **kwargs):
            self.assertEqual(ref["id"], parent["id"])
            self.assertEqual(sessions.owner(ref), source)
            report = Path(directories[0]) / "handover.md"
            self.assertEqual(report.read_text(), transfer)
            self.assertFalse(report.with_name("recent.json").exists())
            self.assertNotIn(str(sessions.transcript(active)), prompt)
            cmd = next(line for line in prompt.splitlines() if line.startswith("git -C "))
            subprocess.run(shlex.split(cmd), check=True, capture_output=True,
                           env=dict(os.environ, GIT_MERGE_AUTOEDIT="no"))

        with patch.object(sessions, "codex_turn", codex), patch.object(sessions, "claude", claude):
            with patch("builtins.input", side_effect=args), patch.object(sessions, "open_agent") as opened:
                sessions.session_action(kind, dict(parent, child_agent=target))
            opened.assert_called_once_with(active)
            child = next(row for row in self.rows() if row["id"] == active["id"])
            self.assertEqual(child["depth"], 1)
            self.assertEqual(sessions.owner(child), target)
            link = child["link"]
            self.assertEqual(sessions.owner(link["parent"]), source)
            preview = dict(sessions.preview_fields(child))
            self.assertIn(sessions.AGENTS[source], preview["Parent agent"])
            self.assertIn(sessions.AGENTS[target], preview["Session"])
            self.assertEqual(preview["Merge folder"], link["repo"])
            self.assertEqual(preview["Merge into"], link["target"])
            if kind == "subtree":
                self.assertEqual(preview["Subtree"], "src/lib")
            self.assertIn("[" + sessions.AGENTS[target] + "]", sessions.tree_row(child, 80))
            root = Path(child["cwd"])
            (root / ("code" if kind == "subtree" else "src/lib/code")).write_text("integrated\n")
            sessions.git(root, "commit", "-qam", "implement")
            plan = sessions.merge_plan(link)
            with patch("builtins.input", return_value="n"), patch.object(sessions, "open_agent") as opened:
                sessions.merge_session(child, plan)
            opened.assert_not_called()
            self.assertEqual(sessions.git(self.repo, "rev-parse", "HEAD"), plan.target_head)
            with patch("builtins.input", return_value="y"), patch.object(sessions, "open_agent", integrate):
                sessions.merge_session(child, plan)
            self.assertEqual(link["last_merge"], plan.tip)
            self.assertEqual((self.repo / "src/lib/code").read_text(), "integrated\n")

    def test_claude_to_codex_branch_and_back(self):
        self.exercise("claude", "codex", "branch")

    def test_codex_to_claude_subtree_and_back(self):
        self.exercise("codex", "claude", "subtree")

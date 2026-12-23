"""Exercise the picker against temporary Claude projects and real local Git history."""
import importlib.machinery
import importlib.util
import json
import os
import shlex
import shutil
import subprocess
import tempfile
import unittest
import uuid
from pathlib import Path
from unittest.mock import patch

loader = importlib.machinery.SourceFileLoader("sessions", str(Path(__file__).with_name("list-sessions")))
spec = importlib.util.spec_from_loader(loader.name, loader)
sessions = importlib.util.module_from_spec(spec)
loader.exec_module(sessions)

HANDOVER = "## Decisions\nKept the public API.\n## Tests\nTwo passed."
CHILD_RESULT = json.dumps(dict(type="result", subtype="success", is_error=False, result=HANDOVER))


class SessionFixture(unittest.TestCase):
    def setUp(self):
        environment = patch.dict(os.environ, HERDR_ENV="")
        environment.start()
        self.addCleanup(environment.stop)
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name).resolve()
        projects = patch.object(sessions, "ROOT", root / "config/projects")
        codex = patch.object(sessions, "CODEX_HOME", root / "codex")
        codex.start()
        self.addCleanup(codex.stop)
        projects.start()
        self.addCleanup(projects.stop)
        self.repo = root / "repo with spaces"
        self.repo.mkdir()
        self.parent = dict(id=str(uuid.uuid4()), cwd=str(self.repo),
                           project=sessions.encode(self.repo))
        self.write_session(self.parent)

    def write_session(self, ref):
        path = sessions.transcript(ref)
        path.parent.mkdir(parents=True, exist_ok=True)
        with path.open("w") as fh:
            for role, content in [("user", "review changes"), ("assistant", [
                    {"type": "text", "text": "tests passed"}, {"type": "tool_use", "text": "private"}])]:
                print(json.dumps(dict(type=role, cwd=ref["cwd"], message=dict(content=content))), file=fh)

    def rows(self, ref=None):
        return sessions.interactive_rows([sessions.transcript(ref or self.parent).parent])


class SessionTests(SessionFixture):
    def test_combined_flags_browse_all_projects(self):
        other = self.repo.parent / "other"
        self.write_session(dict(id=str(uuid.uuid4()), cwd=str(other),
                                project=sessions.encode(other)))
        for flags in (["-ai"], ["-ia"], ["-a", "-i"], ["--interactive", "--all"]):
            with self.subTest(flags=flags), patch.object(sessions, "run_interactive", return_value=None) as picker:
                self.assertEqual(sessions.main(flags), 0)
                rows = picker.call_args.args[0]
                self.assertIsNone(picker.call_args.kwargs["load_ancestors"])
                self.assertEqual({row["cwd"] for row in rows}, {str(self.repo), str(other)})

    def test_invalid_combined_flag_is_rejected(self):
        with patch("builtins.print"), patch.object(sessions, "run_interactive") as picker:
            self.assertEqual(sessions.main(["-aix"]), 2)
        picker.assert_not_called()

    def test_enter_resumes_in_launch_directory(self):
        row = self.rows()[0]
        original = Path.cwd()
        with patch.object(sessions, "run_interactive", return_value=("resume", row)), \
                patch.object(sessions, "claude") as agent, patch("builtins.print") as output:
            self.assertEqual(sessions.main(["-i", "--all"]), 0)
        agent.assert_called_once_with(str(self.repo), "--resume", row["id"])
        output.assert_not_called()
        self.assertEqual(Path.cwd(), original)

    def test_print_command_does_not_launch_claude(self):
        row = self.rows()[0]
        with patch.object(sessions, "run_interactive", return_value=("print", row)), \
                patch.object(sessions, "claude") as agent, patch("builtins.print") as output:
            self.assertEqual(sessions.main(["-i", str(self.repo)]), 0)
        agent.assert_not_called()
        self.assertEqual(shlex.split(output.call_args.args[0]),
                         ["cd", str(self.repo), "&&", "claude", "--resume", row["id"]])

    def test_enter_retries_pending_fork(self):
        link = sessions.new_link(self.parent, "fork", "pending")
        sessions.save_link(link)
        with patch.object(sessions, "launch_child") as launch:
            sessions.session_action("resume", self.rows()[1])
        launch.assert_called_once_with(link, worker=None)

    def test_missing_directory_does_not_launch_elsewhere(self):
        row = dict(self.parent, cwd=str(self.repo / "missing"))
        with patch.object(sessions, "claude") as agent, self.assertRaises(sessions.SessionError):
            sessions.session_action("resume", row)
        agent.assert_not_called()

    def test_tree_connectors_and_narrow_display(self):
        def fork(parent, name, timestamp):
            link = sessions.new_link(parent, "fork", name)
            sessions.save_link(link)
            child = dict(link["child"], link=link)
            self.write_session(child)
            with sessions.transcript(child).open("a") as fh:
                print(json.dumps({"timestamp": timestamp}), file=fh)
            return child

        first = fork(self.parent, "first", "2026-08-02T10:00:00Z")
        fork(first, "nested", "2026-08-03T10:00:00Z")
        fork(self.parent, "second", "2026-08-01T10:00:00Z")
        rows = self.rows()
        labels = [sessions.tree_row(row, 60)[:-10].strip() for row in rows]
        self.assertEqual(labels, ["● [Claude] [main] review changes", "├──● [Claude] first [fork]",
                                  "│  └──● [Claude] nested [fork]", "└──● [Claude] second [fork]"])
        deep = dict(rows[2], connector="│  " * 20 + "└──")
        narrow = sessions.tree_row(deep, 38)
        self.assertEqual(len(narrow), 38)
        self.assertIn("└──● [Claude] nested", narrow)
        self.assertTrue(narrow.endswith(deep["id"][:8]))
        self.assertTrue(sessions.tree_directory(rows[0], True, 70).startswith("│  📁 "))
        self.assertTrue(sessions.tree_directory(rows[1], True, 70).startswith("│  │  📁 "))
        self.assertTrue(sessions.tree_directory(rows[2], False, 70).startswith("│        📁 "))
        self.assertEqual(sessions.fit_path("/a-very-long-directory/repo/项目", 13), "…/repo/项目")
        self.assertEqual(sessions.fit_text("📁 /abc", 5), "📁 /…")

    def test_conversation_preview_uses_shared_files(self):
        link = sessions.new_link(self.parent, "fork", "architecture-review")
        child = dict(link["child"], link=link, title="Review")
        fields = dict(sessions.preview_fields(child))
        self.assertIn("conversation only", fields["Merge into"])
        self.assertNotIn("Merge folder", fields)
        self.assertIn("Claude", fields["Parent agent"])
        self.assertIn("architecture-review [fork]", fields["Session"])
        missing = dict(child, cwd=str(self.repo / "missing"))
        self.assertEqual(dict(sessions.preview_fields(missing))["Git state"], "Unavailable")

    def test_tree_toggle_and_navigation(self):
        import curses
        from unittest.mock import Mock

        child = sessions.new_link(self.parent, "fork", "child")
        sessions.save_link(child)
        rows = self.rows()
        screen = Mock()
        screen.getmaxyx.return_value = (24, 80)
        screen.getch.side_effect = [ord("t"), curses.KEY_RIGHT, ord("t"), 10,
                                    ord("j"), ord("t"), curses.KEY_LEFT, 10]
        with patch("sys.stdin.isatty", return_value=True), patch("sys.stdout.isatty", return_value=True), \
                patch.object(curses, "wrapper", lambda draw: draw(screen)), patch.object(curses, "curs_set"):
            self.assertEqual(sessions.run_interactive(rows), ("resume", rows[1]))
            self.assertEqual(sessions.run_interactive(rows), ("resume", rows[0]))
        self.assertTrue(any("└──● [Claude] child" in call.args[2] for call in screen.addstr.call_args_list))

    def test_selection_is_distinct_from_both_bars(self):
        import curses
        from unittest.mock import Mock

        rows = self.rows()
        screen = Mock()
        screen.getmaxyx.return_value = (24, 80)
        screen.getch.side_effect = map(ord, "tdq")
        with patch("sys.stdin.isatty", return_value=True), patch("sys.stdout.isatty", return_value=True), \
                patch.object(curses, "wrapper", lambda draw: draw(screen)), patch.object(curses, "curs_set"), \
                patch.object(curses, "init_pair") as init, patch.object(curses, "color_pair", side_effect=lambda n: n):
            sessions.run_interactive(rows)
        init.assert_any_call(1, curses.COLOR_BLACK, curses.COLOR_MAGENTA)
        init.assert_any_call(4, curses.COLOR_BLACK, curses.COLOR_YELLOW)
        init.assert_any_call(2, curses.COLOR_BLACK, curses.COLOR_CYAN)
        drawn = {c.args[0]: c.args[2:] for c in screen.addstr.call_args_list}
        self.assertTrue(drawn[1][0].startswith("▸"))
        self.assertEqual([drawn[y][1] for y in range(4)], [2, 1, 1, 2])

    def test_parent_toggle_in_empty_picker_is_lazy_and_cached(self):
        import curses
        from unittest.mock import Mock

        rows = self.rows()
        load = Mock(return_value=rows)
        screen = Mock()
        screen.getmaxyx.return_value = (8, 40)
        screen.getch.side_effect = map(ord, "quuub")
        with patch("sys.stdin.isatty", return_value=True), patch("sys.stdout.isatty", return_value=True), \
                patch.object(curses, "wrapper", lambda draw: draw(screen)), patch.object(curses, "curs_set"):
            self.assertIsNone(sessions.run_interactive([], load))
            load.assert_not_called()
            action, row = sessions.run_interactive([], load)
        load.assert_called_once_with()
        self.assertEqual((action, row["id"]), ("branch", self.parent["id"]))
        self.assertTrue(any("u search parent" in call.args[2] for call in screen.addstr.call_args_list))

    def test_parent_toggle_in_tree_preserves_selection_and_hides_visitors(self):
        import curses
        from unittest.mock import Mock

        child = sessions.new_link(self.parent, "fork", "child")
        sessions.save_link(child)
        self.write_session(child["child"])
        rows = self.rows()
        visitor = dict(rows[0], id=str(uuid.uuid4()))
        load = Mock(return_value=rows + [visitor])
        screen = Mock()
        screen.getmaxyx.return_value = (24, 80)
        screen.getch.side_effect = map(ord, "tjup" "tuGaup")
        with patch("sys.stdin.isatty", return_value=True), patch("sys.stdout.isatty", return_value=True), \
                patch.object(curses, "wrapper", lambda draw: draw(screen)), patch.object(curses, "curs_set"):
            self.assertEqual(sessions.run_interactive(rows, load), ("print", rows[1]))
            self.assertEqual(sessions.run_interactive(rows, load), ("print", rows[0]))

    def test_conversation_fork_and_merge(self):
        with patch.object(sessions, "claude") as agent, patch(
                "builtins.input", side_effect=["review", "y"]):
            sessions.session_action("fork", self.rows()[0])
        main, child = self.rows()
        self.assertTrue(main["main"])
        self.assertTrue(child["pending"])
        args = agent.call_args.args
        self.assertIn("--fork-session", args)
        self.assertIn(child["id"], args)
        self.assertIn(main["id"], args[args.index("--append-system-prompt") + 1])
        self.write_session(child)
        def inspect_merge(cwd, *args, batch=False, capture=False):
            if batch:
                self.assertTrue(capture)
                self.assertEqual(cwd, child["cwd"])
                self.assertEqual(args[args.index("--resume") + 1], child["id"])
                self.assertEqual(args[args.index("--tools") + 1], "")
                self.assertIn("--strict-mcp-config", args)
                self.assertIn("failed approaches", args[-1])
                return CHILD_RESULT
            excerpt = Path(args[args.index("--add-dir") + 1]) / "recent.json"
            report = excerpt.with_name("handover.md")
            self.assertEqual(report.read_text(), HANDOVER)
            self.assertIn(str(report), args[-1])
            self.assertNotIn(HANDOVER, args[-1])
            self.assertIn("tests passed", excerpt.read_text())
            self.assertNotIn("private", excerpt.read_text())
            self.assertIn(str(excerpt), args[-1])

        with patch.object(sessions, "claude", side_effect=inspect_merge) as agent, patch(
                "builtins.input", return_value="y"):
            sessions.session_action("merge", self.rows()[1])
        self.assertEqual(agent.call_count, 2)
        self.assertTrue(agent.call_args_list[0].kwargs["batch"])
        cwd, *args = agent.call_args.args
        self.assertEqual(args[:2], ["--resume", main["id"]])
        self.assertIn(child["id"], args[-1])
        self.assertNotIn("tests passed", args[-1])
        self.assertFalse(Path(args[args.index("--add-dir") + 1]).exists())
        self.assertIn("Conversation only", args[-1])

    def test_invalid_handover_stops_before_parent(self):
        link = sessions.new_link(self.parent, "fork", "review")
        sessions.save_link(link)
        self.write_session(link["child"])
        row = self.rows()[1]
        for response in ("", "bad JSON", "null", '{"subtype":"success","result":" "}',
                         '{"subtype":"success","is_error":true,"result":"failed"}',
                         '{"subtype":"error_max_turns","result":"partial"}'):
            with self.subTest(response=response), patch.object(
                    sessions, "claude", return_value=response) as agent:
                with self.assertRaisesRegex(sessions.SessionError, "handover"):
                    sessions.merge_session(row, sessions.MergePlan())
                agent.assert_called_once()
        with patch.object(sessions, "claude", side_effect=sessions.SessionError("failed")) as agent:
            with self.assertRaises(sessions.SessionError):
                sessions.merge_session(row, sessions.MergePlan())
            agent.assert_called_once()

    def test_cancel_merge_skips_both_agents(self):
        link = sessions.new_link(self.parent, "fork", "review")
        sessions.save_link(link)
        self.write_session(link["child"])
        with patch("builtins.input", return_value="n"), patch.object(sessions, "claude") as agent:
            sessions.session_action("merge", self.rows()[1])
        agent.assert_not_called()

    def test_cancel(self):
        with patch.object(sessions, "claude") as agent, patch(
                "builtins.input", side_effect=["alternative", "n"]):
            sessions.session_action("fork", self.parent)
        agent.assert_not_called()
        self.assertFalse(sessions.state_dir().exists())

    def test_missing_main_forks_child(self):
        link = sessions.new_link(self.parent, "fork", "test")
        sessions.save_link(link)
        self.write_session(link["child"])
        sessions.transcript(self.parent).unlink()
        with patch.object(sessions, "claude", return_value=CHILD_RESULT) as agent:
            sessions.merge_session(self.rows()[0], sessions.MergePlan())
        self.assertEqual(agent.call_count, 2)
        self.assertIn("--fork-session", agent.call_args.args)
        self.assertEqual(agent.call_args.args[2], link["child"]["id"])

    def test_launch_dir_and_path_selection(self):
        self.assertEqual(sessions.resolve_pdir(str(self.repo)), sessions.transcript(self.parent).parent)
        self.assertEqual(sessions.launch_dir([str(self.repo), "/elsewhere"], self.parent["project"]),
                         str(self.repo))

    def test_reject_invalid_name(self):
        for name in ("", "..", "-f", "a/b", "foo;echo", "a b"):
            with self.assertRaises(sessions.SessionError):
                sessions.new_link(self.parent, "fork", name)


@unittest.skipUnless(shutil.which("git"), "Git required")
class GitFixture(SessionFixture):
    def setUp(self):
        super().setUp()
        repo = self.repo
        sessions.git(repo, "init", "-q")
        sessions.git(repo, "symbolic-ref", "HEAD", "refs/heads/main")
        for key, value in [("user.email", "tests@example.com"), ("user.name", "Tests"),
                           ("commit.gpgsign", "false"), ("core.hooksPath", os.devnull)]:
            sessions.git(repo, "config", key, value)
        (repo / "src/lib").mkdir(parents=True)
        (repo / "src/lib/code").write_text("initial\n")
        (repo / "readme").write_text("unchanged\n")
        sessions.git(repo, "add", ".")
        sessions.git(repo, "commit", "-qm", "initial")

    def agent(self, cwd, *args, batch=False, capture=False):
        # Stand in for Claude. Run only the precise command the agent received.
        if capture:
            self.assertTrue(batch)
            self.assertIn(sessions.git(cwd, "rev-parse", "HEAD"), args[-1])
            self.assertIn(sessions.git(cwd, "branch", "--show-current"), args[-1])
            return CHILD_RESULT
        if batch:
            helper = args[args.index("--allowedTools") + 1][5:-1]
            self.assertIn(helper, args[-1])
            self.assertIn("dontAsk", args)
            subprocess.run([helper], cwd=cwd, check=True, capture_output=True)
        else:
            report = Path(args[args.index("--add-dir") + 1]) / "handover.md"
            self.assertEqual(report.read_text(), HANDOVER)
            command = next(line for line in args[-1].splitlines() if line.startswith("git -C "))
            subprocess.run(shlex.split(command), cwd=cwd, check=True, capture_output=True,
                           env=dict(os.environ, GIT_MERGE_AUTOEDIT="no"))


class GitTests(GitFixture):
    def test_merge_badge_tracks_current_tip_and_keeps_history_separate(self):
        link = self.create(self.parent, "branch", "very-long-name-for-some-development")
        self.assertIsNone(self.rows()[1]["integration"])
        child = Path(link["worktree"])
        (child / "readme").write_text("new\n")
        sessions.git(child, "commit", "-qam", "change")
        tip = sessions.git(child, "rev-parse", "HEAD")
        first = self.rows()[1]
        self.assertEqual(first["integration"], dict(state="new", target="main", commit=tip))
        self.assertIn("+ new commits", sessions.tree_row(first, 90))
        self.assertFalse(first["dirty"])
        sessions.git(self.repo, "merge", "--ff-only", tip)
        row = self.rows()[1]
        self.assertEqual(row["integration"], dict(state="merged", target="main", commit=tip))
        self.assertNotIn("last_merge", sessions.load_links()[row["id"]])
        for width in (29, 48, 70, 120):
            for render in (sessions.tree_row, sessions.list_row):
                line = render(row, width)
                self.assertEqual(sessions.text_width(line), width)
                self.assertIn("✓", line)
        sessions.verify_merge(link, tip)
        (child / "readme").write_text("newer\n")
        sessions.git(child, "commit", "-qam", "follow-up")
        row = self.rows()[1]
        self.assertEqual(row["integration"]["state"], "new")
        self.assertIn("new commits", sessions.tree_row(row, 80))
        self.assertNotIn("✓", sessions.list_row(row, 80))
        self.assertEqual(dict(sessions.preview_fields(row))["Last merged"], tip[:12])

    def test_original_checkout_badge_does_not_retarget_detached_merge(self):
        _, source = self.detached_submodule()
        parent = self.session_visiting(source)
        link = self.create(parent, "branch", "fix")
        child = Path(link["worktree"])
        (child / "readme").write_text("fix\n")
        sessions.git(child, "commit", "-qam", "fix")
        tip = sessions.git(child, "rev-parse", "HEAD")
        sessions.git(source, "switch", "-c", "sessions/main")
        sessions.git(source, "merge", "--ff-only", tip)
        row = self.rows(parent)[1]
        self.assertEqual(row["integration"], dict(state="original", target="sessions/main", commit=tip))
        self.assertIn("fix [branch] ✓ in sessions/main", sessions.tree_row(row, 80))
        self.assertEqual(dict(sessions.preview_fields(row))["Merge into"], link["target"])
        self.assertEqual(sessions.load_links()[row["id"]], link)
        self.assertEqual(sessions.git(link["repo"], "rev-parse", "HEAD"), link["base"])

    def test_dirty_checkout_shows_staged_unstaged_and_untracked_changes(self):
        link = self.create(self.parent, "branch", "work")
        child = Path(link["worktree"])
        self.assertFalse(self.rows()[1]["dirty"])
        (child / "readme").write_text("work in progress")
        row = self.rows()[1]
        self.assertTrue(row["dirty"])
        self.assertIn("[branch] ! dirty", sessions.tree_row(row, 80))
        self.assertFalse(self.rows()[0]["dirty"])
        sessions.git(child, "add", "readme")
        self.assertTrue(self.rows()[1]["dirty"])
        sessions.git(child, "commit", "-qm", "first")
        (child / "untracked").write_text("draft")
        row = self.rows()[1]
        self.assertIn("+ new commits ! dirty", sessions.list_row(row, 90))
        self.assertIn("+ new commits ! dirty", sessions.tree_row(row, 90))
        for width in (29, 39, 46, 50, 70):
            for render in (sessions.tree_row, sessions.list_row):
                line = render(row, width)
                self.assertEqual(sessions.text_width(line), width)
                self.assertIn("!", line)
                self.assertIn("+ new", line)
        (child / "untracked").unlink()
        self.assertFalse(self.rows()[1]["dirty"])

    def test_shared_sessions_check_dirty_state_once_per_checkout_per_refresh(self):
        link = sessions.new_link(self.parent, "fork", "review")
        sessions.save_link(link)
        self.write_session(link["child"])
        with patch.object(sessions, "checkout_dirty", wraps=sessions.checkout_dirty) as probe:
            self.assertEqual([row["dirty"] for row in self.rows()], [False, False])
            probe.assert_called_once_with(self.repo)
            (self.repo / "readme").write_text("edit")
            self.assertEqual([row["dirty"] for row in self.rows()], [True, True])
            self.assertEqual(probe.call_count, 2)

    def test_green_and_yellow_badges_preserve_magenta_selection(self):
        import curses
        from unittest.mock import Mock
        link = self.create(self.parent, "branch", "feature")
        child = Path(link["worktree"])
        (child / "readme").write_text("test\n")
        sessions.git(child, "commit", "-qam", "change")
        sessions.git(self.repo, "merge", "--ff-only", link["branch"])
        rows = self.rows()
        screen = Mock()
        screen.getmaxyx.return_value = (32, 80)
        screen.getch.side_effect = map(ord, "jtrq")
        (child / "readme").write_text("follow-up")
        reload_rows = Mock(return_value=self.rows())
        with patch("sys.stdin.isatty", return_value=True), patch("sys.stdout.isatty", return_value=True), \
                patch.object(curses, "wrapper", lambda draw: draw(screen)), patch.object(curses, "curs_set"), \
                patch.object(curses, "init_pair") as init, patch.object(curses, "color_pair", side_effect=lambda n:n):
            sessions.run_interactive(rows, reload_rows=reload_rows)
        reload_rows.assert_called_once_with(False)
        init.assert_any_call(3, curses.COLOR_BLACK, curses.COLOR_GREEN)
        drawn = [c.args for c in screen.addstr.call_args_list if c.args[0] == 2]
        self.assertTrue(any(c[2].startswith("▸") and c[3] == 1 for c in drawn))
        self.assertEqual(sum(c[2].startswith("✓ merged") and c[3] == (3 | curses.A_BOLD) for c in drawn), 4)
        tree_line, badge, dirty = drawn[-3:]
        self.assertIn("feature [branch] ✓ merged", tree_line[2])
        self.assertEqual(tree_line[3], 1)
        self.assertEqual(dirty[2:], ("! dirty", 4 | curses.A_BOLD))
        self.assertEqual(dirty[1], tree_line[2].index("! dirty"))
        self.assertEqual(badge[1], tree_line[2].index("✓ merged"))
        self.assertTrue(tree_line[2].endswith(sessions.short_id(rows[1])))

    def test_reparent_nested_branch_then_merge_directly(self):
        parent = self.create(self.parent, "branch", "noflowy")
        sessions.git(parent["worktree"], "commit", "-qm", "remove flowy", "--allow-empty")
        child = self.create(self.rows()[1], "branch", "opwidth")
        with self.assertRaisesRegex(sessions.SessionError, "does not contain"):
            sessions.reparent_plan(child, self.parent)
        with patch.object(sessions, "claude", self.agent):
            sessions.merge_session(self.rows()[1], sessions.merge_plan(parent))
        review = sessions.new_link(self.rows()[2], "independent", "review")
        sessions.save_link(review)
        self.write_session(review["child"])
        pending = Path(child["worktree"]) / "readme"
        pending.write_text("edits\n")
        proposed = sessions.reparent_plan(child, self.parent)
        self.assertEqual({k for k in child if proposed[0][k] != child[k]}, {"parent", "repo", "target"})
        sessions.apply_reparent(child, proposed)
        sessions.mark_started(child)  # The original launcher exits after the move.
        saved = sessions.load_links()[child["child"]["id"]]
        self.assertEqual(saved["parent"], saved["main"])
        self.assertEqual(saved["repo"], str(self.repo))
        self.assertEqual(saved["target"], "main")
        self.assertEqual(pending.read_text(), "edits\n")
        self.assertEqual(sessions.load_links()[review["child"]["id"]], review)
        with self.assertRaisesRegex(sessions.SessionError, "Commit or set aside"):
            sessions.merge_plan(saved)
        sessions.git(child["worktree"], "commit", "-qam", "change widths")
        rows = {r["id"]: r for r in self.rows()}
        self.assertEqual(rows[review["child"]["id"]]["depth"], 2)
        with patch.object(sessions, "claude", self.agent):
            sessions.merge_session(rows[child["child"]["id"]], sessions.merge_plan(saved))
        self.assertEqual((self.repo / "readme").read_text(), "edits\n")
        self.assertEqual((Path(parent["worktree"]) / "readme").read_text(), "unchanged\n")

    def test_reparent_does_not_move_across_subtrees_or_unrelated_repos(self):
        self.create(self.parent, "subtree", "library", "src/lib")
        child = self.create(self.rows()[1], "branch", "change")
        with self.assertRaisesRegex(sessions.SessionError, "subtree boundary"):
            sessions.reparent_plan(child, self.parent)
        other, _ = self.detached_submodule()
        branch = self.create(self.parent, "branch", "feature")
        sibling = sessions.new_link(self.parent, "branch", "other", directory=other)
        with patch.object(sessions, "claude", self.agent):
            sessions.setup_worktree(sibling)
        sessions.save_link(sibling)
        self.write_session(sibling["child"])
        with self.assertRaisesRegex(sessions.SessionError, "same Git repository"):
            sessions.reparent_plan(branch, sibling["child"])

    def test_reparent_to_sibling_checks_refs_again_and_rejects_stale_merges(self):
        first = self.create(self.parent, "branch", "first")
        second = self.create(self.parent, "branch", "second")
        preview = sessions.reparent_plan(first, second["child"])
        self.assertEqual(preview[0]["target"], second["branch"])
        sessions.git(second["worktree"], "commit", "-qm", "changed", "--allow-empty")
        with self.assertRaisesRegex(sessions.SessionError, "changed"):
            sessions.apply_reparent(first, preview)
        self.assertEqual(sessions.load_links()[first["child"]["id"]], first)
        sessions.apply_reparent(first, sessions.reparent_plan(first, second["child"]))
        with self.assertRaisesRegex(sessions.SessionError, "parent changed"):
            sessions.verify_merge(first, first["base"])
        with self.assertRaisesRegex(sessions.SessionError, "descendant"):
            sessions.reparent_plan(second, first["child"])

    def test_reparent_picker_cancel_confirm_and_keep_selection(self):
        import curses
        from unittest.mock import Mock

        self.create(self.parent, "branch", "noflowy")
        child = self.create(self.rows()[1], "branch", "opwidth")
        screen = Mock()
        screen.getmaxyx.return_value = (24, 90)
        screen.getch.side_effect = map(ord, "tjjP\nqp" "tjjP\nyp")
        with patch("sys.stdin.isatty", return_value=True), patch("sys.stdout.isatty", return_value=True), \
                patch.object(curses, "wrapper", lambda draw: draw(screen)), patch.object(curses, "curs_set"), \
                patch.object(sessions, "claude") as agent:
            for depth in (2, 1):
                action, row = sessions.run_interactive(self.rows(), reload_rows=lambda _: self.rows())
                self.assertEqual((action, row["id"], row["depth"]), ("print", child["child"]["id"], depth))
            agent.assert_not_called()
        self.assertTrue(any("Merge into main" in call.args[2] for call in screen.addstr.call_args_list))

    def test_directory_toggle_and_small_screen_details(self):
        import curses
        from unittest.mock import Mock

        link = self.create(self.parent, "branch", "compiler")
        rows = self.rows()
        screen = Mock()
        screen.getmaxyx.return_value = (8, 40)
        screen.getch.side_effect = [ord("t"), ord("d"), curses.KEY_RIGHT, 9, 9,
                                    ord("d"), ord("d"), curses.KEY_LEFT, curses.KEY_NPAGE, 10]
        with patch("sys.stdin.isatty", return_value=True), patch("sys.stdout.isatty", return_value=True), \
                patch.object(curses, "wrapper", lambda draw: draw(screen)), patch.object(curses, "curs_set"):
            action, selected = sessions.run_interactive(rows)
        self.assertEqual(action, "resume")
        self.assertEqual(selected["id"], link["child"]["id"])
        lines = []
        for call in screen.addstr.call_args_list:
            y, x, text = call.args[:3]
            self.assertTrue(0 <= y < 8)
            self.assertLessEqual(x + len(text) + text.count("📁"), 39)
            lines.append(text)
        self.assertTrue(any("📁" in line and "compiler" in line for line in lines))
        self.assertTrue(any("Merge folder" in line for line in lines))
        self.assertTrue(any("Tab details" in line for line in lines))

    def test_preview_collapses_matching_directories_and_flags_changed_branch(self):
        with patch.object(sessions.Path, "cwd", return_value=self.repo):
            fields = dict(sessions.preview_fields(self.rows()[0]))
        self.assertEqual(fields["Launch + Current + Repo"], str(self.repo))
        self.assertEqual(fields["Git branch"], "main")
        link = self.create(self.parent, "branch", "compiler")
        fields = dict(sessions.preview_fields(dict(self.rows()[1], preferred_repo=self.repo)))
        self.assertEqual(fields["Repo state"], "main")
        self.assertEqual(fields["Git branch"], "sessions/compiler")
        self.assertNotIn("Expected", fields)
        sessions.git(link["worktree"], "checkout", "--detach")
        fields = dict(sessions.preview_fields(self.rows()[1]))
        self.assertEqual(fields["Git state"], "Detached HEAD")
        self.assertEqual(fields["Expected"], "sessions/compiler")
        self.assertEqual(fields["Merge into"], "main")
        self.assertEqual(fields["Merge folder"], str(self.repo))

    def create(self, row, kind, name, prefix=""):
        link = sessions.new_link(row, kind, name, prefix)
        with patch.object(sessions, "claude", self.agent):
            sessions.setup_worktree(link)
        sessions.save_link(link)
        self.write_session(link["child"])
        return link

    def detached_submodule(self):
        workspace = self.repo.parent / "workspace"
        outer = workspace / "outer"
        outer.mkdir(parents=True)
        sessions.git(outer, "init", "-q")
        sessions.git(outer, "-c", "protocol.file.allow=always", "submodule", "add",
                     str(self.repo), "deps/lib")
        sessions.git(outer, "-c", "user.name=Tests", "-c", "user.email=tests@example.com",
                     "-c", "commit.gpgsign=false", "commit", "-qm", "pin dependency")
        source = outer / "deps/lib"
        sessions.git(source, "checkout", "--detach")
        sessions.git(source, "config", "user.name", "Tests")
        sessions.git(source, "config", "user.email", "tests@example.com")
        sessions.git(source, "config", "commit.gpgsign", "false")
        return outer, source

    def session_visiting(self, launch, *visits):
        ref = dict(id=str(uuid.uuid4()), cwd=str(launch), project=sessions.encode(launch))
        self.write_session(ref)
        with sessions.transcript(ref).open("a") as fh:
            for directory in visits:
                print(json.dumps(dict(cwd=str(directory))), file=fh)
        return ref

    def test_local_picker_discovers_only_ancestors_that_visited_checkout(self):
        outer, source = self.detached_submodule()
        workspace = outer.parent
        visitor = self.session_visiting(workspace, source / "src/lib", outer)
        self.session_visiting(workspace, outer, str(source) + "-other")
        self.session_visiting(outer, outer / "deps")
        # The submodule has no Claude project of its own.
        with patch.object(sessions.Path, "cwd", return_value=source), \
                patch.object(sessions, "run_interactive", return_value=None) as picker:
            self.assertEqual(sessions.main(["-i"]), 0)
        self.assertEqual(picker.call_args.args[0], [])
        rows = picker.call_args.kwargs["load_ancestors"]()
        self.assertEqual([row["id"] for row in rows], [visitor["id"]])
        self.assertEqual(sessions.reference(rows[0]), dict(visitor, agent="claude"))
        with patch.object(sessions.Path, "cwd", return_value=source):
            fields = dict(sessions.preview_fields(rows[0]))
        self.assertEqual(fields["Launched in"], str(workspace))
        self.assertEqual(fields["Current + Repo"], str(source))
        self.assertEqual(fields["Git state"], "Detached HEAD (submodule)")
        with patch("builtins.input", return_value=""):
            self.assertEqual(sessions.branch_directory(rows[0]), source)
        with patch.object(sessions, "claude") as agent:
            sessions.session_action("resume", rows[0])
        agent.assert_called_once_with(str(workspace), "--resume", visitor["id"])

    def test_api_payloads_and_mentions_do_not_count_as_visits(self):
        visitor = self.session_visiting(self.repo.parent)
        path = sessions.transcript(visitor)
        with path.open("a") as fh:
            print(json.dumps(dict(type="user", message=dict(content=str(self.repo)))), file=fh)
            trace = dict(type="api-request", timestamp="2026-04-01T12:00:00Z",
                         params=dict(cwd=str(self.repo)))
            print(json.dumps(trace, separators=(",", ":")), file=fh)
        parsed = sessions.parse(path, keep_prompts=12)
        self.assertEqual(parsed["last"], trace["timestamp"])
        self.assertEqual(parsed["cwds"], [str(self.repo.parent)])
        self.assertEqual([r["id"] for r in sessions.local_sessions(self.repo, ancestor_repo=self.repo)],
                         [self.parent["id"]])

    def test_local_picker_preserves_families_and_defaults_to_nested_repo(self):
        outer, source = self.detached_submodule()
        visitor = self.session_visiting(outer, source)
        farther = self.session_visiting(outer.parent, source)
        direct = self.session_visiting(source / "src")
        # An unrelated conversation in the ancestor project must stay hidden.
        self.session_visiting(outer)
        link = sessions.new_link(visitor, "branch", "nested", directory=source)
        with patch.object(sessions, "claude", self.agent):
            sessions.setup_worktree(link)
        sessions.save_link(link)
        self.write_session(link["child"])
        rows = sessions.local_sessions(source / "src")
        self.assertEqual([r["id"] for r in rows], [direct["id"]])
        rows = sessions.local_sessions(source / "src", ancestor_repo=source)
        self.assertEqual([r["id"] for r in rows],
                         [direct["id"], visitor["id"], link["child"]["id"], farther["id"]])
        self.assertEqual(rows[2]["depth"], 1)
        self.assertNotIn("preferred_repo", rows[2])
        with patch("builtins.input", return_value=""):
            self.assertEqual(sessions.branch_directory(rows[1]), source)
            self.assertEqual(sessions.branch_directory(rows[2]), Path(link["worktree"]))
        with patch("builtins.input", return_value="1"):
            self.assertEqual(sessions.branch_directory(rows[1]), outer)

    def test_repository_before_name_and_default_preserves_launch_directory(self):
        cwd = self.repo / "src"
        row = dict(self.parent, cwd=str(cwd), project=sessions.encode(cwd))
        self.write_session(row)
        with patch("builtins.input", side_effect=["", "feature", "", "y"]) as prompts, \
                patch.object(sessions, "claude", self.agent), patch.object(sessions, "launch_fork") as launch:
            sessions.session_action("branch", row)
        self.assertIn("Repository", prompts.call_args_list[0].args[0])
        self.assertIn("branch name", prompts.call_args_list[1].args[0])
        self.assertIn("Worktree location", prompts.call_args_list[2].args[0])
        link = launch.call_args.args[0]
        self.assertEqual(link["repo"], str(self.repo))
        self.assertEqual(Path(link["worktree"]), sessions.worktree_directory(self.repo) / "feature")
        self.assertEqual(Path(link["child"]["cwd"]), Path(link["worktree"]) / "src")

    def test_internal_branch_in_submodule_merges_back_to_original(self):
        outer, source = self.detached_submodule()
        parent = self.session_visiting(source)
        with patch("builtins.input", side_effect=["", "translator", "i", "", "", "y"]), \
                patch.object(sessions, "claude", self.agent), patch.object(sessions, "launch_fork") as launch:
            sessions.session_action("branch", parent)
        link = launch.call_args.args[0]
        child = source / ".worktrees/translator"
        self.assertEqual(link["child"]["cwd"], str(child))
        self.assertEqual(link["repo"], str(source))
        self.assertEqual(link["target"], "sessions/main")
        self.assertNotIn(outer, sessions.worktree_directory(child).parents)
        self.assertEqual(sessions.git(outer, "status", "--porcelain"), "")
        self.write_session(link["child"])
        (child / "readme").write_text("new\n")
        sessions.git(child, "commit", "-qam", "implement")
        with patch.object(sessions, "claude", self.agent):
            sessions.merge_session(self.rows(parent)[1], sessions.merge_plan(link))
        self.assertEqual((source / "readme").read_text(), "new\n")
        self.assertEqual(sessions.git(source, "status", "--porcelain"), "")
        self.assertFalse((source / ".gitignore").exists())

    def test_internal_subtree_reuses_separate_external_merge_target(self):
        sessions.git(self.repo, "checkout", "--detach")
        first = self.create(self.parent, "branch", "first")
        with patch("builtins.input", side_effect=["", "library", "src/lib", "i", "s", "y"]), \
                patch.object(sessions, "claude", self.agent), patch.object(sessions, "launch_fork") as launch:
            sessions.session_action("subtree", self.parent)
        link = launch.call_args.args[0]
        self.assertEqual(link["repo"], first["repo"])
        self.assertTrue((self.repo / ".worktrees/library/code").is_file())
        self.assertEqual(sessions.git(self.repo, "status", "--porcelain"), "")

    def test_custom_worktree_parents_and_literal_exclusions(self):
        for name, directory in [("external", "../custom folder"), ("internal", "local [a]*? 'dir")]:
            with patch("builtins.input", side_effect=["", name, "c", directory, "y"]), \
                    patch.object(sessions, "claude", self.agent), patch.object(sessions, "launch_fork") as launch:
                sessions.session_action("branch", self.parent)
            link = launch.call_args.args[0]
            self.assertEqual(Path(link["worktree"]), (self.repo / directory / name).resolve())
            self.assertEqual(link["repo"], str(self.repo))
            self.assertEqual(sessions.git(self.repo, "status", "--porcelain"), "")
        self.assertEqual(sessions.git(self.repo, "check-ignore", "--", directory + "/internal/"), directory + "/internal/")
        (self.repo / directory / "other").touch()
        self.assertIn("other", sessions.git(self.repo, "status", "--porcelain", "-uall"))

    def test_worktree_cancel_and_unsafe_locations_leave_git_untouched(self):
        exclude = self.repo / ".git/info/exclude"
        with exclude.open("a") as rules:
            rules.write("\n/.worktrees\n")
        before = exclude.read_bytes()
        with patch.object(sessions, "claude") as agent:
            for answers in (["q"], ["c", ""], ["c", "q"], ["i", "n"]):
                with patch("builtins.input", side_effect=["", "feature", *answers]):
                    sessions.session_action("branch", self.parent)
            (self.repo / ".worktrees").symlink_to(self.repo.parent)
            for answers in (["i"], ["c", ".git"], ["c", "."], ["c", "readme"]):
                with patch("builtins.input", side_effect=["", "readme", *answers]), \
                        self.assertRaisesRegex(sessions.SessionError, "Worktree path unavailable"):
                    sessions.session_action("branch", self.parent)
            agent.assert_not_called()
        self.assertEqual(before, exclude.read_bytes())
        self.assertEqual(sessions.load_links(), {})

    def test_choose_submodule_from_repository_session(self):
        outer, source = self.detached_submodule()
        row = dict(self.parent, cwd=str(outer), project=sessions.encode(outer),
                   link=dict(branch=sessions.git(outer, "branch", "--show-current"),
                             worktree=str(outer), main=self.parent))
        self.write_session(row)
        for choice, expected in [("", outer), ("1", outer), ("2", source), ("deps/lib", source)]:
            with self.subTest(choice=choice), patch("builtins.input", return_value=choice):
                self.assertEqual(sessions.branch_directory(row), expected)
        with patch("builtins.input", side_effect=["2", "logic", "src/lib", "", "s", "y"]), \
                patch.object(sessions, "claude", self.agent), patch.object(sessions, "launch_fork") as launch:
            sessions.session_action("subtree", row)
        link = launch.call_args.args[0]
        self.assertEqual(link["parent"]["cwd"], str(outer))
        self.assertEqual(link["detached_source"], str(source))
        self.assertTrue((Path(link["worktree"]) / "code").is_file())
        self.assertEqual(sessions.git(outer, "status", "--porcelain"), "")

    def test_repository_cancel_and_uninitialized_submodule(self):
        outer, _ = self.detached_submodule()
        sessions.git(outer, "submodule", "deinit", "--", "deps/lib")
        row = dict(self.parent, cwd=str(outer), project=sessions.encode(outer))
        with patch("builtins.input", return_value="q") as prompt:
            sessions.session_action("branch", row)
        prompt.assert_called_once()
        with patch("builtins.input", return_value="2") as prompt, self.assertRaisesRegex(
                sessions.SessionError, "not initialized"):
            sessions.session_action("branch", row)
        prompt.assert_called_once()
        self.assertFalse(sessions.state_dir().exists())

    def test_workspace_session_branches_from_detached_submodule(self):
        outer, source = self.detached_submodule()
        workspace = outer.parent
        head = sessions.git(source, "rev-parse", "HEAD")
        parent = dict(self.parent, cwd=str(workspace), project=sessions.encode(workspace),
                      cwds=[str(workspace), str(source)])
        self.write_session(parent)

        with patch("builtins.input", side_effect=["", "to-mlir", "", "s", "y"]), \
                patch.object(sessions, "claude", self.agent), patch.object(sessions, "launch_fork") as launch:
            sessions.session_action("branch", parent)
        link = launch.call_args.args[0]
        self.assertTrue(link["create_base"])
        self.assertEqual(link["parent"]["cwd"], str(workspace))
        self.assertEqual(link["detached_source"], str(source))
        self.assertEqual(sessions.git(link["worktree"], "branch", "--show-current"), "sessions/to-mlir")
        for key in ("repo", "worktree"):
            self.assertNotIn(outer, Path(link[key]).parents)
        self.write_session(link["child"])
        fields = dict(sessions.preview_fields(self.rows(parent)[1]))
        self.assertEqual(fields["Git branch"], "sessions/to-mlir")
        self.assertEqual(fields["Merge into"], link["target"])
        self.assertEqual(fields["Merge folder"], link["repo"])
        (Path(link["worktree"]) / "readme").write_text("updated\n")
        sessions.git(link["worktree"], "commit", "-qam", "export MLIR")
        with patch.object(sessions, "claude", self.agent):
            sessions.merge_session(self.rows(parent)[1], sessions.merge_plan(link))
        self.assertEqual((Path(link["repo"]) / "readme").read_text(), "updated\n")
        self.assertEqual((source / "readme").read_text(), "unchanged\n")
        self.assertEqual(sessions.git(source, "branch", "--show-current"), "")
        self.assertEqual(sessions.git(source, "rev-parse", "HEAD"), head)
        self.assertEqual(sessions.git(outer, "status", "--porcelain"), "")

        sibling = sessions.new_link(parent, "branch", "tests", directory=source)
        self.assertEqual(sibling["repo"], link["repo"])
        self.assertEqual(sibling["head"], sessions.git(link["repo"], "rev-parse", "HEAD"))
        self.assertEqual(len(sessions.setup_commands(sibling)), 1)
        with patch.object(sessions, "claude", self.agent):
            sessions.setup_worktree(sibling)
        self.assertEqual((Path(sibling["worktree"]) / "readme").read_text(), "updated\n")

    def test_default_detached_merge_updates_original_submodule(self):
        outer, source = self.detached_submodule()
        parent = self.session_visiting(source)
        head = sessions.git(source, "rev-parse", "HEAD")
        with patch("builtins.input", side_effect=["", "read_fix", "", "", "", "y"]), \
                patch.object(sessions, "claude", self.agent), patch.object(sessions, "launch_fork") as launch:
            sessions.session_action("branch", parent)
        link = launch.call_args.args[0]
        self.assertEqual(link["target"], "sessions/main")
        self.assertEqual(link["repo"], str(source))
        self.assertNotIn("detached_source", link)
        self.assertEqual(sessions.git(source, "branch", "--show-current"), "sessions/main")
        self.assertEqual(sessions.git(source, "rev-parse", "HEAD"), head)
        self.assertEqual(sessions.git(outer, "status", "--porcelain"), "")
        checkout = Path(link["worktree"])
        self.assertFalse(list(checkout.parent.glob(".base-*")))
        self.write_session(link["child"])
        row = self.rows(parent)[1]
        self.assertEqual(dict(sessions.preview_fields(row))["Merge folder"], str(source))
        (checkout / "readme").write_text("change\n")
        sessions.git(checkout, "commit", "-qam", "fix")
        with patch.object(sessions, "claude", self.agent):
            sessions.merge_session(row, sessions.merge_plan(link))
        self.assertEqual((source / "readme").read_text(), "change\n")
        self.assertEqual(sessions.git(outer, "diff", "--name-only"), "deps/lib")
        self.assertEqual(sessions.git(outer, "diff", "--cached", "--name-only"), "")

    def test_detached_custom_target_for_subtree(self):
        sessions.git(self.repo, "checkout", "--detach")
        with patch("builtins.input", side_effect=["", "library", "src/lib", "", "y", "dev/local", "y"]), \
                patch.object(sessions, "claude", self.agent), patch.object(sessions, "launch_fork") as launch:
            sessions.session_action("subtree", self.parent)
        link = launch.call_args.args[0]
        self.assertEqual(sessions.git(self.repo, "branch", "--show-current"), "dev/local")
        self.assertEqual(link["repo"], str(self.repo))
        self.write_session(link["child"])
        (Path(link["worktree"]) / "code").write_text("updated\n")
        sessions.git(link["worktree"], "commit", "-qam", "change library")
        with patch.object(sessions, "claude", self.agent):
            sessions.merge_session(self.rows()[1], sessions.merge_plan(link))
        self.assertEqual((self.repo / "src/lib/code").read_text(), "updated\n")

    def test_detached_no_changes_before_confirmation(self):
        sessions.git(self.repo, "checkout", "--detach")
        head = sessions.git(self.repo, "rev-parse", "HEAD")
        for answers in (["q"], ["y", "q"], ["", "", "n"], ["y", "main", "q"],
                        ["y", "sessions/feature", "q"], ["y", "invalid..ref", "q"]):
            with self.subTest(answers=answers), patch("builtins.input", side_effect=["", "feature", "", *answers]), \
                    patch.object(sessions, "claude") as agent:
                sessions.session_action("branch", self.parent)
                agent.assert_not_called()
                self.assertEqual(sessions.git(self.repo, "branch", "--show-current"), "")
                self.assertEqual(sessions.git(self.repo, "rev-parse", "HEAD"), head)
                self.assertEqual(sessions.git(self.repo, "branch", "--list", "sessions/*"), "")
                self.assertFalse(sessions.state_dir().exists())

    def test_existing_isolated_target_survives_later_in_place_setup(self):
        sessions.git(self.repo, "checkout", "--detach")
        old = self.create(self.parent, "branch", "old")
        with patch("builtins.input", side_effect=["", "another", "", "y", "", "y"]), \
                patch.object(sessions, "claude", self.agent), patch.object(sessions, "launch_fork"):
            sessions.session_action("branch", self.parent)
        saved = sessions.load_links()[old["child"]["id"]]
        self.assertEqual(saved["repo"], old["repo"])
        self.assertEqual(saved["target"], old["target"])
        (Path(old["worktree"]) / "readme").write_text("isolated\n")
        sessions.git(old["worktree"], "commit", "-qam", "isolated")
        plan = sessions.merge_plan(saved)
        self.assertEqual(shlex.split(plan.command)[2], old["repo"])

    def test_detached_subtree_rejoins_only_in_integration_worktree(self):
        sessions.git(self.repo, "checkout", "--detach")
        head = sessions.git(self.repo, "rev-parse", "HEAD")
        link = self.create(self.parent, "subtree", "library", "src/lib")
        self.assertNotEqual(sessions.git(link["repo"], "rev-parse", "HEAD"), head)
        self.assertEqual(sessions.git(self.repo, "rev-parse", "HEAD"), head)
        self.assertEqual(sessions.git(self.repo, "branch", "--show-current"), "")
        self.assertTrue((Path(link["worktree"]) / "code").exists())

    def test_detached_source_changed_before_confirmation(self):
        sessions.git(self.repo, "checkout", "--detach")
        link = sessions.new_link(self.parent, "branch", "feature")
        with patch("builtins.input", side_effect=["", ""]):
            local = sessions.new_link(self.parent, "branch", "feature", choose_target=sessions.choose_integration)
        sessions.git(self.repo, "checkout", "main")
        for choice in (link, local):
            with patch.object(sessions, "claude") as agent, self.assertRaises(sessions.SessionError):
                sessions.setup_worktree(choice)
            agent.assert_not_called()

    def test_nested_branch_from_subtree(self):
        outer = self.create(self.parent, "subtree", "library", "src/lib")
        source = Path(outer["worktree"])
        self.assertIn("└──● [Claude] library [subtree src/lib]", sessions.tree_row(self.rows()[1], 60))
        self.assertTrue((source / "code").is_file())
        self.assertFalse((source / "readme").exists())
        inner = self.create(self.rows()[1], "branch", "refactor")
        main, subtree, branch = self.rows(inner["child"])
        self.assertEqual([r["depth"] for r in (main, subtree, branch)], [0, 1, 2])
        self.assertEqual(inner["main"]["id"], main["id"])
        with patch.object(sessions, "claude") as agent:
            sessions.launch_fork(inner)
        args = agent.call_args.args
        self.assertIn(subtree["id"], args)
        self.assertIn(main["id"], args[args.index("--append-system-prompt") + 1])
        worktree = Path(inner["worktree"])
        (worktree / "code").write_text("updated\n")
        sessions.git(worktree, "commit", "-qam", "change")
        with patch.object(sessions, "claude", self.agent):
            sessions.merge_session(branch, sessions.merge_plan(inner))
            self.assertEqual((source / "code").read_text(), "updated\n")
            self.assertEqual((self.repo / "src/lib/code").read_text(), "initial\n")
            sessions.merge_session(subtree, sessions.merge_plan(outer))
        self.assertEqual((self.repo / "src/lib/code").read_text(), "updated\n")
        self.assertEqual((self.repo / "readme").read_text(), "unchanged\n")
        self.assertFalse((self.repo / "code").exists())
        self.assertIsNone(sessions.merge_plan(outer).command)
        self.assertIn("merged " + sessions.git(source, "rev-parse", "HEAD")[:8], sessions.tree_row(self.rows()[1], 70))

    def test_dirty_changed_or_conflicting_checkout(self):
        with self.assertRaises(sessions.SessionError):
            sessions.new_link(self.parent, "subtree", "escape", "../src")
        link = self.create(self.parent, "branch", "test")
        with self.assertRaises(sessions.SessionError):
            sessions.new_link(self.parent, "branch", "test")
        path = Path(link["worktree"]) / "readme"
        path.write_text("different\n")
        with self.assertRaises(sessions.SessionError):
            sessions.merge_plan(link)
        sessions.git(path.parent, "commit", "-qam", "change")
        plan = sessions.merge_plan(link)
        with patch.object(sessions, "claude", return_value=CHILD_RESULT):
            with self.assertRaisesRegex(sessions.SessionError, "Merge incomplete"):
                sessions.merge_session(self.rows()[1], plan)
        sessions.git(self.repo, "checkout", "-qb", "other")
        with self.assertRaises(sessions.SessionError):
            sessions.merge_plan(link)
        (self.repo / "untracked").touch()
        with self.assertRaises(sessions.SessionError):
            sessions.new_link(self.parent, "branch", "dirty")

    def test_plan_invalidated_by_new_target_commit(self):
        link = self.create(self.parent, "branch", "race")
        sessions.git(link["worktree"], "commit", "-qm", "source", "--allow-empty")
        plan = sessions.merge_plan(link)
        sessions.git(self.repo, "commit", "-qm", "parent", "--allow-empty")
        with patch.object(sessions, "claude") as agent, self.assertRaisesRegex(
                sessions.SessionError, "plan changed"):
            sessions.merge_session(self.rows()[1], plan)
        agent.assert_not_called()

    def test_source_changes_during_handover(self):
        link = self.create(self.parent, "branch", "race")
        sessions.git(link["worktree"], "commit", "-qm", "first", "--allow-empty")
        plan = sessions.merge_plan(link)

        def concurrent_commit(*args, **kwargs):
            sessions.git(link["worktree"], "commit", "-qm", "second", "--allow-empty")
            return CHILD_RESULT

        with patch.object(sessions, "claude", side_effect=concurrent_commit) as agent:
            with self.assertRaisesRegex(sessions.SessionError, "changed during handover"):
                sessions.merge_session(self.rows()[1], plan)
        agent.assert_called_once()
        self.assertEqual(sessions.git(self.repo, "rev-parse", "HEAD"), plan.target_head)

    def test_agent_did_not_create_worktree(self):
        link = sessions.new_link(self.parent, "branch", "test")
        with patch.object(sessions, "claude"), self.assertRaises((OSError, sessions.SessionError)):
            sessions.setup_worktree(link)
        self.assertFalse(sessions.state_dir().exists())


if __name__ == "__main__":
    unittest.main()

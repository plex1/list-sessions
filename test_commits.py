"""Real local Git hooks and synthetic Claude / Codex conversations."""
import io
import json
import os
import subprocess
import uuid
from contextlib import redirect_stdout
from datetime import datetime, timezone
from pathlib import Path
from unittest.mock import patch

import test_list_sessions as base
from test_agents import write_codex

s = base.sessions


class CommitTests(base.GitFixture):
    def setUp(self):
        super().setUp()
        s.git(self.repo, "config", "--unset", "core.hooksPath")
        self.link = s.new_link(self.parent, "independent", "hierarchy")
        s.save_link(self.link)
        self.child = self.link["child"]
        self.write_session(self.child)
        self.hook = self.repo / ".git/hooks/post-commit"

    def track(self, repo=None):
        with redirect_stdout(io.StringIO()):
            s.install_tracking(repo or self.repo)

    def commit(self, ref=None, repo=None):
        env = s.agent_environment(s.owner(ref) if ref else "claude", ref["id"] if ref else None)
        repo = repo or self.repo
        result = subprocess.run(["git", "commit", "-q", "--allow-empty", "-m", "test"],
                                cwd=repo, env=env, text=True, capture_output=True, check=True)
        self.assertNotIn("list-sessions:", result.stderr)
        return s.git(repo, "rev-parse", "HEAD")

    def test_post_commit_attributes_two_sessions_in_one_checkout(self):
        self.track()
        self.track()
        first = self.commit(self.child)
        self.commit()
        second = self.commit(self.parent)
        parent, child = self.rows()
        self.assertEqual([c["commit"] for c in parent["commits"]], [second])
        self.assertEqual([c["commit"] for c in child["commits"]], [first])
        self.assertEqual(child["commits"][0]["branch"], "main")
        self.assertIn("✓ committed " + first[:8], s.tree_row(child, 100))
        self.assertIn("Committed", dict(s.preview_fields(child)))
        self.assertNotIn("last_merge", s.load_links()[self.child["id"]])
        record = s.commit_folder(s.state_dir(), self.child) / (first + ".json")
        self.assertEqual(record.stat().st_mode & 0o777, 0o600)
        s.git(self.repo, "switch", "-c", "previous", first + "^")
        row = self.rows()[1]
        self.assertFalse(row["commits"][0]["included"])
        self.assertNotIn("committed", s.tree_row(row, 100))

    def test_existing_hook_and_custom_path_are_untouched(self):
        self.hook.write_text("#!/bin/sh\nexit 0\n")
        self.hook.chmod(0o755)
        with self.assertRaisesRegex(s.SessionError, "Kept existing"):
            self.track()
        self.assertEqual(self.hook.read_text(), "#!/bin/sh\nexit 0\n")
        self.assertEqual(self.hook.stat().st_mode & 0o777, 0o755)
        custom = self.repo.parent / "custom"
        s.git(self.repo, "config", "core.hooksPath", str(custom))
        with self.assertRaisesRegex(s.SessionError, "Custom hooks"):
            self.track()
        self.assertFalse(custom.exists())

    def test_agent_identity_follows_actual_fork_and_resume(self):
        codex = write_codex(self.repo)
        with patch.dict(os.environ, CODEX_THREAD_ID=codex["id"], LIST_SESSIONS_ID=self.parent["id"]), \
                patch("subprocess.run") as run:
            run.return_value.returncode = 0
            s.claude(str(self.repo), "--resume", self.parent["id"], "--fork-session",
                     "--session-id", self.child["id"])
            env = run.call_args.kwargs["env"]
            self.assertNotIn("CODEX_THREAD_ID", env)
            self.assertEqual(env["LIST_SESSIONS_ID"], self.child["id"])
            self.assertEqual(env["LIST_SESSIONS_AGENT"], "claude")
            s.open_agent(codex)
            self.assertEqual(run.call_args.kwargs["env"]["LIST_SESSIONS_ID"], codex["id"])
            s.claude(str(self.repo), "-p", "--resume", self.child["id"], batch=True)
            self.assertNotIn("LIST_SESSIONS_ID", run.call_args.kwargs["env"])

    def test_linked_worktree_shares_hook_and_native_identity(self):
        self.track()
        codex = write_codex(self.repo)
        worktree = self.repo.parent / "linked"
        s.git(self.repo, "worktree", "add", "-qb", "side", str(worktree))
        env = s.agent_environment("codex", str(uuid.uuid4()))
        env["CODEX_THREAD_ID"] = codex["id"]
        subprocess.run(["git", "commit", "-qm", "linked", "--allow-empty"], cwd=worktree, env=env, check=True)
        row = dict(codex)
        s.mark_commits([row])
        self.assertEqual(row["commits"][0]["repo"], str(worktree))
        self.assertEqual(row["commits"][0]["source"], "hook")
        self.assertEqual(row["commits"][0]["branch"], "side")

    def test_private_git_metadata_fallback(self):
        oid = self.commit()
        record = dict(source="hook", repo=str(self.repo), branch="main", commit=oid)
        real = s.save_job
        def restricted(path, data):
            if s.state_dir() in path.parents:
                raise PermissionError
            real(path, data)
        with patch.object(s, "save_job", side_effect=restricted):
            s.save_commit_record(self.child, record)
        self.assertEqual(self.rows()[1]["commits"][0]["commit"], oid)
        self.assertEqual(s.git(self.repo, "status", "--porcelain"), "")

    def test_claude_report_must_be_explicit_recent_and_confirmed(self):
        oid = self.commit()
        stamp = datetime.now(timezone.utc).isoformat()
        path = s.transcript(self.child)
        def add(role, message, when=stamp, sid=self.child["id"]):
            with path.open("a") as stream:
                print(json.dumps(dict(type=role, sessionId=sid, timestamp=when, message=dict(content=message))),
                      file=stream)
        report = "Committed as " + oid[:9]
        add("user", report)
        add("assistant", "Please review " + oid[:9])
        add("assistant", f"Review all work since {oid[:9]}, committed or not.")
        add("assistant", "I have not committed " + oid[:9])
        add("assistant", report, sid=self.parent["id"])
        add("assistant", report, "2020-10-10T00:00:00Z")
        add("assistant", "Committed as deadbeef")
        self.assertFalse(self.rows()[1]["commits"])
        add("assistant", report)
        row = self.rows()[1]
        self.assertIn("≈ committed", s.tree_row(row, 80))
        self.assertIn("Inferred", dict(s.preview_fields(row)))
        with redirect_stdout(io.StringIO()):
            self.assertEqual(s.main(["commits", "hierarchy", "--confirm", oid[:9]]), 0)
        row = self.rows()[1]
        self.assertEqual([r["source"] for r in row["commits"]], ["confirmed"])
        self.assertIn("✓ committed", s.tree_row(row, 80))

    def test_codex_inference_across_submodule_and_superproject(self):
        outer, submodule = base.GitTests.detached_submodule(self)
        ref = write_codex(submodule)
        a = self.commit(repo=submodule)
        b = self.commit(repo=outer)
        with s.transcript(ref).open("a") as stream:
            print(file=stream)
            print(json.dumps(dict(type="response_item", timestamp=datetime.now(timezone.utc).isoformat(),
                  payload=dict(type="message", role="assistant", content=f"Committed changes.\n- {a[:8]}\n- {b[:8]}"))),
                  file=stream)
        s.load_commit_reports(ref)
        s.mark_commits([ref])
        self.assertEqual({c["commit"] for c in ref["commits"]}, {a, b})
        self.assertEqual(s.commit_badge(ref), "≈ committed (2)")

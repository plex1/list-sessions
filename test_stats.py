"""Local-only activity aggregation, attribution and picker navigation."""
import curses
import io
import json
import time
import uuid
from contextlib import redirect_stdout
from datetime import datetime, timezone
from pathlib import Path
from unittest.mock import Mock, patch

import test_list_sessions as base

s = base.sessions


def session(agent, project, prompts=(), spans=(), changes=(), tokens=()):
    return dict(project=project, agent=agent, prompts=prompts, spans=spans, changes=changes, tokens=tokens)


def stamp(ts):
    return datetime.fromtimestamp(ts, timezone.utc).isoformat()


class ActivityTests(base.SessionFixture):
    def setUp(self):
        super().setUp()
        self.today = s.day_start(datetime(2026, 12, 24).date())

    def test_parallelism_midnight_and_comparison(self):
        a = self.today
        index = [session("codex", "/one", [a-400, a+30], [(a-10, a+100)]),
                 session("claude", "/two", [a+90], [(a+40, a+120)], [(a+1, 4, 3, "hook")])], []
        report = s.activity_stats(index, 1, now=a+900)
        totals = report["totals"]
        self.assertEqual((totals["messages"], totals["active"]), (2, 360))
        self.assertEqual((totals["work"], totals["wall"], totals["parallel"], totals["peak"]), (180, 120, 60, 2))
        self.assertEqual(totals["multiple"], 1.5)
        self.assertEqual(report["previous"]["work"], 10)
        self.assertEqual(report["previous"]["messages"], 1)
        self.assertEqual(report["hours"]["claude"][0], 80)
        self.assertEqual(report["days"][-1]["commits"], 1)
        self.assertEqual(report["days"][-2]["work"], 10)
        self.assertEqual(s.interval_stats([(0,10),(10,20)]), (20,0,1))
        data = s.activity_stats(index, 7, "/one", a+900)
        self.assertEqual(data["totals"]["commits"], 0)
        self.assertEqual(data["totals"]["work"], 110)
        self.assertEqual(data["totals"]["sessions"], 1)
        self.assertEqual(data["totals"]["days"], 2)

    def test_claude_real_prompts_only_cache_and_turn_duration(self):
        a = self.today
        path = s.transcript(self.parent)
        rows = [
            dict(type="user", timestamp=stamp(a), cwd=str(self.repo), message=dict(content="private question")),
            dict(type="user", timestamp=stamp(a+2), isMeta=True, message=dict(content="metadata")),
            dict(type="user", timestamp=stamp(a+3), message=dict(content=[dict(type="tool_result", text="ignore")])),
            dict(type="user", timestamp=stamp(a+4), isSidechain=True, message=dict(content="subagent")),
            dict(type="assistant", timestamp=stamp(a+6), message=dict(id="part", usage=dict(output_tokens=12))),
            dict(type="assistant", timestamp=stamp(a+8), message=dict(id="part", usage=dict(output_tokens=20))),
            dict(type="system", timestamp=stamp(a+11), subtype="turn_duration", durationMs=11000)]
        path.write_text("bad line\n"+"\n".join(map(json.dumps,rows))+"\n")
        report = s.activity_stats(s.activity_index(), 1, now=a+600)
        self.assertEqual(report["totals"]["messages"], 1)
        self.assertEqual(report["totals"]["work"], 11)
        self.assertEqual(report["totals"]["tokens"], 20)
        cache, = (s.state_dir()/"activity-v1").glob("*.json")
        self.assertNotIn("private question", cache.read_text())
        self.assertNotIn("private question", json.dumps(report))
        self.assertEqual(cache.stat().st_mode & 0o777, 0o600)
        with patch.object(s, "scan_activity", side_effect=AssertionError("unchanged file reparsed")):
            s.activity_index()
        with path.open("a") as fh:
            print(json.dumps(dict(rows[0], timestamp=stamp(a+120))),file=fh)
        self.assertEqual(s.activity_stats(s.activity_index(), 1, now=a+600)["totals"]["messages"], 2)

    def test_codex_mirrored_messages_cumulative_tokens_and_old_fork_history(self):
        a = self.today
        sid = str(uuid.uuid4())
        path = s.CODEX_HOME/"sessions"/(sid+".jsonl")
        path.parent.mkdir(parents=True)
        def event(offset, kind, **payload):
            return json.dumps(dict(timestamp=stamp(a+offset),type=kind,payload=payload))
        rows = [event(0,"session_meta",id=sid,cwd=str(self.repo)),
                event(-5,"response_item",type="message",role="user",content="inherited"),
                event(1,"response_item",type="message",role="user",content="<environment_context>"),
                event(2,"response_item",type="message",role="user",content="question"),
                event(3,"event_msg",type="user_message",message="question"),
                event(4,"response_item",type="reasoning",content="ignore"),
                event(6,"event_msg",type="task_complete",duration_ms=4000)]
        for n in [10,10,30]:
            rows.append(event(6,"event_msg",type="token_count",info=dict(total_token_usage=dict(output_tokens=n))))
        path.write_text("\n".join(rows))
        report = s.activity_stats(s.activity_index(), 0, now=a+600)
        self.assertEqual(report["agents"]["codex"]["tokens"], 30)
        self.assertEqual(report["totals"]["messages"], 1)
        self.assertEqual(report["totals"]["work"], 4)
        path.write_text("\n".join(rows+[event(6,"token_usage_record",usage=dict(output_tokens=25))]))
        self.assertEqual(s.activity_stats(s.activity_index(), 0, now=a+600)["totals"]["tokens"], 25)

    def test_picker_switch_metric_period_project_and_return(self):
        screen = Mock()
        screen.getmaxyx.return_value = (30,90)
        screen.getch.side_effect = [ord("m"), curses.KEY_RIGHT, ord("p"), ord("j"), 10, ord("q")]
        with patch.object(s,"activity_index",return_value=([session("claude","/test")],[])):
            s.stats_picker(screen,0,1,2)
        lines = [c.args[2] for c in screen.addstr.call_args_list]
        for label in ("[30d]", "COMMITS", "/test"):
            self.assertTrue(any(label in line for line in lines))

    def test_linked_fork_excludes_repeated_prompts_tokens_and_work(self):
        link = s.new_link(self.parent, "fork", "review")
        s.save_link(link)
        start = self.today
        source = [dict(type="user", timestamp=stamp(start), cwd=str(self.repo), message=dict(content="hi")),
                  dict(type="assistant", timestamp=stamp(start+20), message=dict(usage=dict(output_tokens=40)))]
        path = s.transcript(self.parent)
        path.write_text("\n".join(map(json.dumps,source))+"\n")
        s.transcript(link["child"]).write_text(path.read_text()+json.dumps(dict(source[0],timestamp=stamp(start+60))))
        report = s.activity_stats(s.activity_index(), 1, now=start+180)
        self.assertEqual(report["totals"]["messages"], 2)
        self.assertEqual(report["totals"]["tokens"], 40)
        self.assertEqual(report["totals"]["work"], 20)
        self.assertEqual(report["totals"]["peak"], 1)

    def test_empty_report_json_and_bad_filter(self):
        with redirect_stdout(io.StringIO()) as out:
            self.assertEqual(s.main(["stats","--days","all","--json"]),0)
        report = json.loads(out.getvalue())
        self.assertGreaterEqual(len(report["days"]),85)
        self.assertEqual(report["totals"]["peak"],0)
        with self.assertRaises(s.SessionError):
            s.activity_stats(([],[]), 91)


class ActivityGitTests(base.GitFixture):
    def test_real_commit_counted_once_across_branch_and_hook(self):
        link = s.new_link(self.parent,"branch","topic")
        with patch.object(s,"claude",side_effect=self.agent):
            s.setup_worktree(link)
        s.save_link(link)
        child = link["child"]
        self.write_session(child)
        path = s.transcript(child)
        with path.open("a") as output:
            print(json.dumps(dict(timestamp=stamp(time.time()),type="user",cwd=child["cwd"],
                                  message=dict(content="work"))),file=output)
        repo = Path(link["worktree"])
        (repo/"readme").write_text("two\nlines\n")
        s.git(repo,"commit","-qam","change")
        oid = s.git(repo,"rev-parse","HEAD")
        s.save_commit_record(child,dict(repo=str(repo),commit=oid,source="hook",branch=link["branch"]))
        data = s.activity_stats(s.activity_index(), 7, str(self.repo))
        self.assertEqual(data["branches"][0]["state"],"new")
        self.assertEqual(data["totals"]["commits"],1)
        self.assertEqual(data["totals"]["hook"],1)
        self.assertEqual((data["totals"]["added"],data["totals"]["deleted"]),(2,1))
        self.assertEqual(data["days"][-1]["commits"],1)
        s.git(self.repo,"merge","--ff-only",oid)
        with patch.object(time, "time", return_value=link["created_at"]+120):
            s.verify_merge(link,oid)
        s.verify_merge(link,oid)
        updated = s.activity_stats(s.activity_index(),7,now=link["created_at"]+200)
        self.assertEqual(updated["totals"]["merge_time"],120)
        self.assertEqual(updated["totals"]["merged"],1)
        self.assertEqual(updated["branches"][0]["state"],"merged")

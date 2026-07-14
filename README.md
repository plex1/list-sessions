# list-sessions

A tiny, zero-dependency CLI to **list, recap, and interactively browse your
[Claude Code](https://claude.com/claude-code) sessions** — straight from the
transcript files Claude Code writes under `~/.claude/projects/`.

It shows the same AI-generated titles as the `claude --resume` picker, plus the
launch directory, an "active span / idle time" recap, and your last few prompts
per session — so you can actually find *that one session* you were working in.

```
  -workspaces-myrepo   (12 sessions)
  last activity        started     session id  lines  title                                       launch dir
  ------------------------------------------------------------------------------------------------------------
  2026-06-16T11:00:57  2026-06-15  c209a7c7…    494  Find session for energy reuse study         ~/code/myrepo
  2026-06-16T09:27:09  2026-06-08  752fcad2…   3300  Clarify CEC checking command usage          ~/code/myrepo
```

## Requirements

- **Python 3.8+** (standard library only — no pip install, no venv, no deps).
- Interactive mode (`-i`) uses `curses`. That's built in on macOS/Linux; on
  **Windows** install `windows-curses` (`pip install windows-curses`). All the
  non-interactive modes work everywhere.

## Install

It's a single file. Clone and run it, or drop it on your `PATH`:

```bash
git clone https://github.com/<you>/list-sessions.git
cd list-sessions
./list-sessions                       # run in place

# ...or make it a global command:
ln -s "$PWD/list-sessions" ~/.local/bin/list-sessions
```

## Usage

```text
list-sessions                # sessions for the project matching the current dir
list-sessions -a | --all     # every project under ~/.claude/projects
list-sessions <project>      # a project folder name, or a path whose project is resolved
list-sessions -f | --full    # full session ids (copy/paste into `claude --resume`)
list-sessions -r | --recap   # add a recap line: active span, idle time, last prompt
list-sessions -i | --interactive   # TUI: arrow through sessions, preview recent prompts
list-sessions -h | --help
```

Sessions are sorted most-recent-activity first. Resume one with:

```bash
claude --resume <session-id>
```

### Interactive mode

`list-sessions -i` opens a two-pane terminal UI: the session list on top, and a
preview of the **last ~12 prompts** of the highlighted session below — so you
get context, not just the last message.

- `↑`/`↓` (or `j`/`k`) move · `PgUp`/`PgDn` · `g`/`G` top/bottom · `q` quit
- `Enter` prints the resume command to stdout, so you can jump straight in:

```bash
eval "$(list-sessions -i)"     # browse, hit Enter, drop into that session
```

Combine with `--all` to browse every project at once (rows are tagged with the
launch dir, and the printed command `cd`s into the right directory first).

## How it works

Claude Code stores each session as an `<id>.jsonl` transcript under
`~/.claude/projects/<encoded-cwd>/`, where `<encoded-cwd>` is the launch
directory with every non-alphanumeric character replaced by `-`
(so `/home/me/code/myrepo` → `-home-me-code-myrepo`). There is no index file;
this tool just scans those transcripts and pulls out the title (`ai-title`),
timestamps, launch dir, and recent prompts.

Transcript entries each carry a `cwd`, but it tracks the **shell's** working
directory, which drifts as tools `cd` around during a session — so the last one
in a transcript is often some subdirectory. Only the *launch* dir names the
project folder, and `claude --resume <id>` only searches the project folder for
the directory you invoke it from. So the launch dir is recovered as the first
`cwd` in the transcript whose encoding matches the project folder's name — that
is the dir the printed resume command `cd`s to.

Set `CLAUDE_CONFIG_DIR` to point at a non-default Claude config location;
otherwise it uses `~/.claude`.

> **Note:** the transcript layout is an internal Claude Code detail, not a public
> API — it can change between Claude Code versions. Tested against Claude Code
> 2.1.x.

## License

MIT — see [LICENSE](LICENSE).

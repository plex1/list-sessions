# list-sessions

Browse, fork and merge your [Claude Code](https://claude.com/claude-code)
sessions from the terminal. The single-file Python CLI reads transcripts
from `~/.claude/projects/` and lets Claude manage Git branches and subtrees.

See [Development workflows](#development-workflows) for examples of parallel
features, competing experiments, component development and side investigations.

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
git clone https://github.com/plex1/list-sessions.git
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
list-sessions -i | --interactive   # browse, fork, branch, split subtrees and merge
list-sessions -ai            # browse all projects interactively (-a -i)
list-sessions -h | --help
```

The table lists recent activity first. Resume one with:

```bash
claude --resume <session-id>
```

### Interactive mode

`list-sessions -i` opens a two-pane terminal UI: the session list on top, and a
preview of the **last ~12 prompts** of the highlighted session below — so you
get context, not just the last message.

- `↑`/`↓` (or `j`/`k`) move · `PgUp`/`PgDn` · `g`/`G` top/bottom · `q` quit
- `Enter` opens Claude Code directly in the selected session's launch directory.
  When Claude exits, your shell is still in its original directory.
- `p` prints a resume command for an existing session without launching Claude.

Use `list-sessions -ai` (or `-ia`) to browse every project. To return to a branch,
press `t`, highlight the branch and press `Enter`. Claude opens in its worktree.

### Start inside a nested repository

If you started Claude in a parent workspace and later worked in a dependency,
you can run the picker directly from that dependency. For example, from the
workspace where you launched Claude, run

```bash
cd rtlscout/deps/spire-hdl
list-sessions -i
```

Inside Git, `-i` shows local sessions first, followed by sessions launched in
ancestor directories whose transcripts record a working directory in this
checkout. It checks the nearest ancestors first and keeps linked branches
together. A path mentioned only in a prompt does not count as a visit.

Select the workspace session and press `b` or `s`. The repository prompt
defaults to the checkout where you ran the picker. Press Enter to accept it,
then name the branch and review the plan. The original workspace session
remains the parent. Pressing Enter on that session in the picker still
resumes Claude in its original launch directory.

### Visual branch tree

Press `t` to switch between the list and the tree. Both views keep your
selection, recent prompts and session actions. In the tree, `←` jumps to the
parent and `→` to the first child. Use `↑` and `↓` to visit other branches.

```text
● [main] Improve compiler performance                  c209a7c7
├──● parser [subtree src/parser]                       85f42c1a
│  └──● fast-path [branch] · merged c3df029e           6042cfc1
└──● review [fork]                                     bd4c5b97
○ Standalone session                                   71ca0ff3
```

Lines show the session relationships recorded by this picker. A merged
commit ID marks the last Git merge the picker verified. Independent
sessions appear as open circles.

### Branch and merge sessions

Run `list-sessions -i` and highlight a conversation. The first session you
branch from becomes the **main session** for that family. It can live on any
Git branch. The picker groups its descendants under it, even when they run
in different directories.

| Key | What happens after confirmation |
| --- | --- |
| `f` | Fork the conversation in the same directory. Both sessions share files. |
| `b` | Fork into a new Git branch and worktree containing the full repository. |
| `s` | Split a tracked directory into its own Git branch and worktree, then fork there. |
| `m` | Ask the child for a handover, then open the parent for review and integration. |

These keys start Claude Code directly. Use a recent, authenticated Claude Code CLI with
`--fork-session` and `--session-id`. Git actions also need a POSIX shell, Git
with worktree support and, for `s`, `git subtree`. Agent calls use your Claude
account. Work only in repositories you trust.

#### Choose the repository first

Press `b` or `s` to choose the Git repository **before naming the branch**.
The highlighted session stays the conversation parent. The repository you
choose determines which files and Git history the agent works with.

```text
Git repository: /work/rtlscout
  1  . (current repository)
  2  deps/spire-hdl (submodule)
Repository number or path [1], q cancels:
```

Here, Enter keeps the session's current repository. Enter `2` or
`deps/spire-hdl` to work on the submodule alone. When you find an ancestor
session from inside the submodule, the default changes to `[2]`. The picker also lists
nested submodules. It leaves uninitialized submodules untouched. If you
choose the current repository, a session launched in a subdirectory opens
in the same relative location in the new worktree.

#### Example

1. In a clean repository, select your current session and press `s`. Press Enter
   to keep the repository. Enter `parser` as the name and `src/parser` as the
   repository-relative directory.
   Review the commands and confirm with `y`.
2. Claude opens a fork on `sessions/parser`. The worktree root contains the
   contents of `src/parser`. Ask Claude to make, test and commit the change.
3. To try a variation, run the picker again, highlight `parser` and press `b`.
   Accept the current repository and name the branch `fast-path`. Its context
   includes the parser conversation and the main session ID and transcript path.
4. Select `fast-path` and press `m` to merge into `parser`. Then select
   `parser` and press `m` to integrate the result under `src/parser` in the
   original checkout. Review conflicts with Claude before accepting a resolution.

#### Branch from a workspace or detached submodule

You can press `b` without running `git worktree add` first. For example, if
your session started in a workspace above the repository you want to edit,
use the existing conversation as the parent.

1. Run `list-sessions -ai`, select the workspace session and press `b`.
2. If the launch directory is outside Git, the picker lists recently visited
   repositories under it. Choose a number or type a workspace-relative path
   such as `rtlscout/deps/spire-hdl`. Enter accepts the first entry when shown.
3. Name the branch `to-mlir`, check the source commit and worktree locations,
   then confirm with `y`.
   The agent creates the worktrees and opens the fork on `sessions/to-mlir`.

When the source has a **detached HEAD**, the agent also creates a named
integration branch under `session-bases/` with its own worktree. Pressing
`m` merges there and resumes the parent conversation. Later branches from
the same parent session and detached commit reuse that integration worktree,
including any changes already merged. Submodule worktrees go outside the
enclosing repository. The original checkout stays detached and the enclosing
repository's submodule pointer stays unchanged.

#### What the agents do

- **Setup** uses the current checked-out commit. A one-shot Claude agent gets
  a temporary shell command for the displayed Git operations. It creates
  `sessions/<name>` in a sibling directory at `<repo>.sessions/<name>`.
  Subtrees use `git subtree split --rejoin`, which can add a history-only
  commit to the parent branch. The picker checks the resulting branch, file
  tree and ancestry before starting the interactive fork.

#### What happens when you press `m`

Select the child and review the proposed merge. One confirmation starts
both agents in sequence, including for conversation-only merges.

1. **Child handover.** Claude resumes the child for one extra turn with
   tools disabled. It uses the available conversation history to summarize
   objectives, changes, key files, design decisions and rationale, failed
   approaches, test results, limitations and integration recommendations.
   This turn uses your Claude account. It does not run tests or change code.
2. **Parent review.** The picker checks the merge plan again. It stops if
   the handover fails, is empty or the plan has changed. Otherwise, Claude
   resumes the parent, compares the handover with the parent's objectives
   and can consult the child's last 12 text turns and full transcript.
   If the parent transcript has expired, Claude forks the child conversation
   in the parent's directory.
3. **Integration and validation.** For Git changes, the parent agent reviews
   the diff, runs `git merge --no-ff` or `git subtree merge` if safe, handles
   conflicts and runs relevant tests. Plain forks and commits already in
   the target history skip the Git merge.
4. **Parent summary.** Claude records decisions, lessons learned, verified
   results, remaining risks and next steps in its reply. The conversations
   stay separate. The picker removes the temporary handover and excerpt
   files when the parent exits. For Git merges, it checks the target history
   and shows the last verified merged commit in the preview.

Git actions require clean checkouts. Commit changes in the child
before merging. The picker checks both checkouts and stops if either tip
changes during confirmation. It leaves branches and worktrees in place.
If interrupted, check the displayed locations for partial Git operations.
After a successful setup, a pending row lets you retry the fork with Enter.

Session links are local JSON files under `$CLAUDE_CONFIG_DIR/list-sessions/`
(default `~/.claude/list-sessions/`). They contain IDs, paths and Git metadata.
Only forks created through this picker have a recorded merge destination.

## Development workflows

Start with `list-sessions -i` and press `t` to see the tree. Select the
session you want to branch **from**. When you're ready to bring the work
back, select the **child** and press `m`. Each merge goes up one level.

| I want to… | Key | Where the work happens |
| --- | --- | --- |
| [Build independent features](#parallel-feature-development) | `b` | One full checkout per feature |
| [Compare alternative solutions](#competing-experiments) | `b` | Separate checkouts starting at the same commit |
| [Work on one component](#component-development) | `s`, then `b` | A tracked directory becomes the root of its own checkout |
| [Investigate a question](#side-investigations) | `f` | A separate conversation sharing the parent's files |

### Parallel feature development

Use the main session to agree on interfaces and decide how to test the
combined changes. Give each branch a task that can be completed independently.

```text
● [main] RTLScout development
├──● improve-search [branch]
├──● lean-integration [branch]
└──● benchmark-suite [branch]
```

1. Select the main session and press `b` to create `improve-search`. Ask
   Claude to implement, test and commit the change in that worktree.
2. Open another terminal, run `list-sessions -i` and select **main again**
   for each sibling branch. Start each agent separately to work in parallel.
3. Merge one child at a time with `m`. Review the combined changes with
   Claude and run the integration tests before merging the next child.

### Competing experiments

Use sibling branches when you want to keep just one implementation.

```text
● [main] Reduce circuit area
├──● rewrite-first [branch]
└──● balance-first [branch]
```

1. In the main session, record the baseline, benchmark command and acceptance
   criteria. For example, minimize area while meeting a fixed timing target.
2. Press `b` on main for each approach. Check that both setup previews show
   the same starting commit. Give both agents the same inputs and constraints.
3. Ask each agent to report area, timing and test results in its final reply.
   Compare the reports before pressing `m` on the winner. Leave the other
   branch unmerged so you can revisit it later.

### Component development

Use a subtree when a component can be built or tested on its own. If a task
needs files elsewhere in the repository, use a full branch with `b`.

```text
● [main] RTLScout
├──● evaluator [subtree src/evaluator]
│  ├──● yosys-support [branch]
│  └──● openroad-support [branch]
└──● documentation [branch]
```

1. Press `s` on main, accept the repository and name the session `evaluator`.
   Enter `src/evaluator` as the tracked directory. Its contents become the
   new worktree root.
2. Select **evaluator** and press `b` for each tool integration. Both children
   inherit the evaluator conversation and a reference to the main session.
3. Press `m` on each child to integrate its commits into `evaluator`. Test
   both tools together there. Then press `m` on `evaluator` to bring the
   result back under `src/evaluator` and run the full repository tests.

### Side investigations

Use a conversation fork for a focused question that needs no file changes.

```text
● [main] Implement a new algorithm
├──● investigate-paper [fork]
├──● review-correctness [fork]
└──● investigate-performance [fork]
```

1. Select main and press `f`. Give the fork a narrow, read-only task, such as
   “Check the algorithm's assumptions against the implementation. List any
   counterexamples and the relevant files. Leave the files unchanged.”
2. Press `m` on the fork to bring its findings into the parent conversation.
   If you want to try a fix, select main and create a branch with `b`.

**Forks share files.** Any edits are visible in the parent checkout
immediately, even if you never merge the conversation.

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
is the directory the picker uses to resume the session.

Set `CLAUDE_CONFIG_DIR` to point at a non-default Claude config location;
otherwise it uses `~/.claude`.

> **Note:** the transcript layout is an internal Claude Code detail, not a public
> API — it can change between Claude Code versions. Tested against Claude Code
> 2.1.x.

## Tests

Run `python3 -m unittest -v`. The tests use temporary repositories, real
Git commands and a stand-in for Claude. They require no model credentials.

## License

MIT — see [LICENSE](LICENSE).

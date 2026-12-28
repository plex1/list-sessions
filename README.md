# list-sessions

Browse, fork and merge **Claude Code and Codex** sessions in one terminal
picker. Press `t` to see how your sessions relate and `a` to switch agents.
Use `n` for an **independent** conversation without parent details or
`N` (Shift+N) to include the parent and main session IDs.
See [Development workflows](#development-workflows)
for a mixed-agent example and other ways to organize your work.
You can also [ask the parent agent to merge a child](#ask-the-parent-agent-to-merge-a-child)
without opening the picker.

The [Android companion](android/README.md) connects over SSH, including
through Tailscale. Browse the same session tree, switch between live Herdr
tabs, send prompts, and complete branch and merge workflows on your phone.
You can [dictate a draft](android/README.md#dictate-a-draft) with CPU Whisper,
send a correction while an agent works, interrupt its current turn or
[queue follow-ups](android/README.md#send-now-stop-or-queue) for idle turns.

```text
● [Claude] [main] Spire HDL development              c209a7c7
├──● [Codex] to-mlir [branch]                        019ac156
│  ├──● [Claude] architecture-review [fork]          6042cfc1
│  ├──● [Codex] independent-tests [independent]      019b1311
│  └──● [Codex] sequential-support [branch]          019b1312
└──● [Claude] evaluator [subtree src/evaluator]       85f42c1a
```

## Requirements

- **Python 3.8+** (standard library only — no pip install, no venv, no deps).
- Interactive mode (`-i`) uses `curses`. That's built in on macOS/Linux; on
  **Windows** install `windows-curses` (`pip install windows-curses`). All the
  non-interactive modes work everywhere.

## Install

It's a single file. Clone and run it, or drop it on your `PATH`:

```bash
git clone --branch feature/session-branches https://github.com/plex1/list-sessions.git
cd list-sessions
./list-sessions                       # run in place

# ...or make it a global command:
ln -s "$PWD/list-sessions" ~/.local/bin/list-sessions
```

## Usage

```text
list-sessions                # sessions for the project matching the current dir
list-sessions -a | --all     # all Claude and Codex projects
list-sessions <project>      # a project folder name, or a path whose project is resolved
list-sessions -f | --full    # full session IDs
list-sessions -r | --recap   # add a recap line: active span, idle time, last prompt
list-sessions -i | --interactive   # browse, fork, branch, split subtrees and merge
list-sessions -ai            # browse all projects interactively (-a -i)
list-sessions -i --no-herdr  # use the original same-terminal workflow inside Herdr
list-sessions stats           # seven-day activity dashboard
list-sessions track .         # install a local post-commit hook for this repository
list-sessions commits NAME    # inspect commits for a linked session
list-sessions --wait-for parent  # wake this Herdr agent when the parent is idle
list-sessions --wait-status      # inspect this session's current or last wait
list-sessions --cancel-wait      # cancel its pending wait
list-sessions -h | --help
```

The table includes the agent, last activity, start date, session ID, line
count, title and launch directory. Short IDs use the first eight characters
for Claude and the last eight for Codex, since nearby Codex sessions often
share a prefix. Use `-f` for full IDs and `-r` for active span, idle time
and the last prompt.

### Activity dashboard

Press **`S`** (Shift+S) in the list or tree, or tap **Stats** on
[Android](android/README.md#activity-dashboard). The dashboard opens across
all local projects, including closed sessions. It reads existing data without
starting agents, changing Git history or running a background monitor.

| Key | Action |
| --- | --- |
| `←` / `→` | Switch between today, 7 days, 30 days and all time. |
| `p` | Pick a project with the arrow keys and Enter. Choose All projects to reset. |
| `m` | Cycle the calendar through messages, commits, prompt time and agent time. |
| `↑` / `↓`, `PgUp` / `PgDn` | Scroll through the agent comparison, Git activity, projects and daily totals. |
| `r` | Refresh the report. |
| `q` | Return to the picker. |

For a weekly review, press `S`, select your project with `p`, then press
`m` to see commit activity. Scroll to Git to find worktrees with unmerged
changes. Use the tree to review those sessions before integrating them.

```bash
list-sessions stats --days 1
list-sessions stats --days 30 --project .
list-sessions stats --days all --json
```

**How to read the numbers**

- **Messages** count user prompts. The parser skips tool results, known
  setup messages and duplicate transcript streams. Copied prompts with the
  same timestamp and text count once. Automated prompts can still appear.
- **Prompt time** estimates activity by counting up to five minutes after
  each prompt. Overlapping windows count once across sessions. This is a
  proxy for interaction and cannot measure time spent reading or coding.
- **Agent time** adds recorded turn durations and estimates missing spans
  from consecutive events up to ten minutes apart. It can include waits.
  **Parallelism** divides agent time by the elapsed time with at least one
  active agent. Two agents running together for an hour give two agent
  hours, one elapsed hour and 2× parallelism. Output token counts depend
  on the logs available for each agent.
- **Commits** count unique Git hashes by commit date. The breakdown
  separates [tracked and confirmed commits](#track-commits-in-shared-checkouts),
  first-parent commits from linked branches since their base, and inferred
  reports checked against Git. Untracked historical work can be missing.
  Added and deleted lines use Git's numeric diff totals, excluding binaries.
- **Projects** use launch directories and group linked worktrees with
  their repository. **Integrated now** checks current Git ancestry regardless
  of the selected period. New worktrees record their creation and first
  verified merge for the period counts and average time to first merge.
  Earlier links without timestamps are excluded from these timing metrics.

Dates use the computer's local clock. The selected period includes today
so far and compares with the preceding calendar period. The calendar always
shows 13 weeks, including the current week. The JSON `days` array includes
that calendar. Use the `start` and `end` fields to select the report dates.

The first scan can take a few seconds. A private cache in
`~/.claude/list-sessions/activity-v1/` stores timestamps, counts, launch
paths, identifiers, commit references and prompt fingerprints. It omits
conversation text. Deleting this cache causes the next report to rebuild it.

### Interactive mode

`list-sessions -i` opens the current project with a preview of up to 12 recent
prompts. Use `list-sessions -ai` (or `-ia`) to browse every project.

- `↑`/`↓` or `j`/`k` move through sessions. Use `PgUp`/`PgDn` to page,
  `g`/`G` to jump to the top or bottom and `q` to quit.
- `Enter` resumes the highlighted session with its original agent in its
  launch directory. Your shell stays in the original directory when you exit.
- `p` prints the corresponding `claude --resume` or `codex resume` command.
- `P` (Shift+P) changes a child's parent within its session tree.
- `t` toggles the tree. Highlight a branch and press `Enter` to reopen its worktree.
- `d` in the tree shows or hides a launch directory beneath each session.
- `Tab` cycles through preview details when the terminal is too short to show them all.
- `u` toggles sessions from parent directories that visited the current Git
  checkout. This starts **off** each time you run `list-sessions -i`.
- `a` switches the **child agent** shown in the footer for the next `n`, `N`, `f`, `b`
  or `s`. Moving to another row restores the default, the highlighted agent.
  The command-line flag `-a` means all projects.

### Keep the picker open in Herdr

[Herdr](https://herdr.dev/) is optional. In a regular terminal, or if its CLI
or socket is unavailable at startup, the picker keeps the original behavior.
It launches the agent in the same terminal and exits when the agent returns.
Use `--no-herdr` to force that behavior anywhere.

Inside Herdr, run `list-sessions -i` once in a dedicated tab. The picker
stays open while you work in other tabs. For example, with the picker in
tab 1 and [Herdr's default shortcuts](https://herdr.dev/tui/docs/config-reference/),

1. Press `t` and highlight your development session. Press `Enter` to focus
   its existing agent or open it in a new tab.
2. Press `Ctrl+B`, release it, then press `1` to return to the picker.
   Use the picker's actual tab number if it isn't the first tab.
3. Press `a` if you want to switch agents, then `b`. Choose the repository,
   name the branch, choose a worktree location and confirm in the new tab.
   The picker also opens a new tab for `f`, `n`, `N` and `s`.
4. Switch back to the picker while the agent works. The list and tree
   refresh about every three seconds. Press `r` to refresh immediately.
   The picker keeps your selection and tree settings.
5. Select a child and press `m` when the agents are ready. Review the plan
   in the merge tab. The picker focuses an idle parent and sends it the
   review request, or opens the parent in the merge tab if it is closed.
   Leave the merge tab open until the handover and Git checks finish.
   A busy or blocked parent must finish before it can receive a merge.

The merge tab shows both session names, for example `Merge · to_mlir → main`.
If the parent reopens there, the tab becomes `Claude · main` or `Codex · main`
after the parent goes idle and the Git merge is verified. If the parent
already has its own tab, it keeps its name and the separate workflow tab
becomes `Merged · to_mlir → main`. The picker respects manual tab renames.

`Ctrl+B` then `p` or `n` moves to the previous or next tab. Pressing `q`
in the picker leaves agents running. The picker never closes your tabs.
When an agent exits or you cancel, its tab returns to the shell. The `p`
key inside the picker still prints a resume command and exits.

The status column shows Herdr's reported agent state, such as `Working`,
`Blocked`, `Idle` or `Done`. `Open` means a tracked tab has no reported
agent state yet. `Closed` means the picker found no matching live session.
Herdr can omit a session ID or report a different ID for a Claude fork.
The picker tracks its own launches and checks Claude's foreground session
records when the IDs disagree. For externally started agents, it needs an
agent and session ID match. Two conversations can share the same directory.

### Wait for another agent from inside a conversation

Start a child normally, for example with `N` on `to_mlir`. In the child
conversation, use the optional [wait-for-agent skill](skills/wait-for-agent/SKILL.md).
You can decide what to wait for at any point, without restarting the child.

> Wait until my parent is idle. Then review the MLIR translation for signed
> arithmetic errors and missing tests. Leave the files unchanged.

Or, to watch a different session, say “Wait for `to_mlir` to go idle, then
check the documentation against the implementation.”

To install the skill from the repository root, link it for the CLIs you use.

```bash
mkdir -p ~/.claude/skills ~/.codex/skills
ln -s "$PWD/skills/wait-for-agent" ~/.claude/skills/
ln -s "$PWD/skills/wait-for-agent" ~/.codex/skills/
```

Open a new agent session to pick up the skill. You can also invoke it
explicitly with `/wait-for-agent` in Claude or `$wait-for-agent` in Codex.
The child runs one of these commands from its own Herdr pane.

| Command | Target |
| --- | --- |
| `list-sessions --wait-for parent` | Immediate parent recorded by the picker |
| `list-sessions --wait-for main` | Root of the linked family |
| `list-sessions --wait-for to_mlir` | A unique live linked name, session ID, or Herdr pane ID |

Keep both agent tabs open. The picker can be closed. A local background
process checks the same statuses you see in the tree. After five seconds
of consecutive `Idle` or `Done` observations, it sends one readiness message
to the requesting conversation when that agent is also idle. An already-idle
target qualifies. `Working`, `Blocked` and unknown states reset the timer.
Idle can mean the agent is waiting for input, so check its work before
assuming it finished successfully.

The watcher sends no task text or transcript to the other agent. Polling
makes no model calls. The wake-up starts a new turn in the requesting
session, which can count toward usage. Ask the same child to check or cancel
its wait with `--wait-status` or `--cancel-wait`. Only one wait can run per
requesting session. Losing the Herdr connection, changing sessions or
closing a watched pane stops the wait. This feature requires access to
Herdr's local socket and the agent session IDs.

### Start inside a nested repository

If you started a session in a parent workspace and later worked in a dependency,
you can run the picker directly from that dependency. For example, from the
workspace where you launched the agent, run

```bash
cd rtlscout/deps/spire-hdl
list-sessions -i
```

`-i` starts with sessions launched in `spire-hdl` and their linked families.
You can branch directly from a session started here. If you want to use a
session from a parent workspace, press **`u`** in the list or tree. This also
works when the local list is empty.

With `u parent dirs ON`, the picker also shows sessions launched in ancestor
directories whose transcripts record a working directory in this checkout.
It checks the nearest ancestors first. A path mentioned only in a prompt does
not count as a visit. Press `u` again to hide these extra sessions. Linked
parents and children stay together in either view. `-ai` still shows all
projects.

Select the workspace session and press `b` or `s`. The repository prompt
defaults to the checkout where you ran the picker. Press Enter to accept it,
then name the branch, choose a location and review the plan. The original workspace session
remains the parent. Pressing Enter on that session in the picker still
resumes the agent in its original launch directory.

### Visual branch tree

Press `t` to switch between the list and the tree. Both views keep your
selection, recent prompts and session actions. In the tree, `←` jumps to the
parent and `→` to the first child. Use `↑` and `↓` to visit other branches.

```text
● [Claude] [main] Improve compiler performance       c209a7c7
├──● [Codex] parser [subtree src/parser]             019ac156
│  └──● [Codex] fast-path [branch] ✓ merged c3df029e 019b1312
└──● [Claude] review [fork]                          bd4c5b97
○ [Codex] Standalone session                         019c0ff3
```

Lines show the session relationships recorded by this picker. In both
views the **magenta bar and ▸** mark the selected session. Git badges stay
visible on the selection bar. Press `r` to refresh, including outside Herdr.

- A green **✓ merged** means the recorded target contains the current
  child tip. The hash identifies that child commit. This also detects
  fast-forwards and manual merges. A fresh branch at its base has no badge.
- A green **✓ in sessions/main** means the original checkout contains the
  tip on the named branch while the separate integration target does not.
  Check **Merge into** before pressing `m`. The badge never retargets a merge.
- Yellow **+ new commits** marks a branch or subtree with commits beyond
  its base that are still outside the target. This includes its first commit.
- Yellow **! dirty** marks staged, unstaged or untracked changes in the
  checkout. Sessions sharing that checkout share the warning. A green
  merge badge can appear alongside it when the committed work is already
  integrated. Narrow terminals abbreviate the warning to **!**.
- **Last merged** is historical when the current merge cannot be confirmed.
  The preview retains the last verified hash.

These checks use commit ancestry. They do not detect equivalent changes
from squashes or cherry-picks. Conversation-only merges have no Git badge.

Press `d` in the tree to see which sessions share files. For example,
`architecture-review` is a fork in the same worktree as `to-mlir`.

```text
● [Claude] [main] Spire HDL development
│  📁 …/rtlscout/deps/spire-hdl
└──● [Codex] to-mlir [branch]
   │  📁 …/rtlscout.spire-hdl.sessions/to-mlir
   └──● [Claude] architecture-review [fork]
         📁 …/rtlscout.spire-hdl.sessions/to-mlir
```

### Track commits in shared checkouts

An independent session or fork can commit directly on its parent's branch.
To see which session created a commit, enable tracking once in each Git
repository. Linked worktrees share a hook. A submodule and its enclosing
repository each need their own.

```bash
list-sessions track .
list-sessions track deps/library
```

Start or resume agents through the picker so their commands inherit the
session ID. The hook also recognizes a native `CODEX_THREAD_ID` or
`CLAUDE_CODE_SESSION_ID`. Commits without a recognized session ID are
ignored. Set `LIST_SESSIONS_TRACK=0` to skip recording for a command.
The hook records the commit hash, repository, branch and session identity
locally under `$CLAUDE_CONFIG_DIR/list-sessions/commits` (normally
`~/.claude/list-sessions/commits`). If a sandbox blocks that write, the
hook tries `list-sessions/commits` inside Git's common metadata directory.
It leaves tracked files and commit messages alone.

The installer only creates a missing default `post-commit` hook. If you
maintain your own hooks, keep them and invoke `list-sessions --record-commit`
from your existing post-commit handler. The generated hook refers to the
installed script by absolute path. If you move the script, update the hook.

Press `r` in the picker. **✓ committed** shows tracked or manually confirmed
commits still present in their respective checkouts. **≈ committed** means
at least one attribution is inferred. Select the session for per-commit
details. Worktree branches retain their merge badges. A direct commit never
marks a conversation as merged.

For older sessions, the picker looks for explicit assistant commit reports
in local transcripts and checks hashes and commit times against the launch
repository and its superproject. It accepts reports made within 15 minutes
of the commit. This can miss commits and cannot establish authorship by
itself. Inspect a linked session by name or ID before confirming a match.

```bash
list-sessions commits example
list-sessions commits example --json
list-sessions commits example --confirm abc1234
```

Confirmation stores a local attribution for that commit. It never performs
a merge. Uncommitted edits still belong to the checkout as a whole.

### Read the preview before branching or merging

The preview in both views shows the session's launch directory, the directory
where you ran the picker and the default repository for `b` or `s`. Identical
paths share a line. For a workspace session selected with `u`, you might see

```text
Session         [Claude] Spire HDL development
Launched in     /scratch/farnold/eda_package
Current + Repo  …/rtlscout/deps/spire-hdl
Git state       Detached HEAD (submodule)
```

Highlight a branch or subtree to check where `m` will send the handover
and merge the commits. If you chose a separate integration worktree,
the **merge folder** can differ from the parent agent's launch directory.

```text
Session        [Codex] to-mlir [branch]
Launch + Repo  …/rtlscout.spire-hdl.sessions/to-mlir
Current dir    …/rtlscout/deps/spire-hdl
Git branch     sessions/to-mlir
Parent agent   Claude 78b84bd0 (main)
Merge into     session-bases/78b84bd0-ed4e4de495df
Merge folder   …/rtlscout.spire-hdl.sessions/.base-78b84bd0-ed4e4de495df
```

The preview shows the checked-out branch and flags a different recorded
branch as **Expected**. Subtrees also show the destination prefix. Forks and
independent sessions return findings to the parent without a Git merge.
The picker rechecks the Git state when you request a merge.

### Branch and merge sessions

Run `list-sessions -i` and highlight a conversation. The first session you
branch from becomes the **main session** for that family. It can live on any
Git branch. The picker groups its descendants under it, even when they run
in different directories.

| Key | What happens after confirmation |
| --- | --- |
| `n` | Independent · no parent info. Share files and start without mentioning the parent. |
| `N` | Independent · with parent IDs. Share files and introduce the parent and main session by agent and ID. |
| `f` | Fork the conversation in the same directory. Both sessions share files. |
| `b` | Fork into a new Git branch and worktree containing the full repository. |
| `s` | Split a tracked directory into its own Git branch and worktree, then fork there. |
| `m` | Ask the child for a handover, then open the parent for review and integration. |
| `P` | Reparent a child and update where future handovers and merges go. |

Use an authenticated CLI for each agent you run. Claude Code needs
`--fork-session` and `--session-id`. Codex needs `exec fork`, `--json`,
`--ephemeral` and `resume`. Git actions require a POSIX shell, Git worktrees
and, for `s`, `git subtree`. Work only in repositories you trust.

#### Move a branch to a different parent

Suppose you created `opwidth` under `noflowy` and have since merged `noflowy`
into `main`. To send future `opwidth` changes directly to `main`,

1. Run `list-sessions -i`, press `t`, highlight **opwidth** and press **Shift+P**.
2. Select **main** with the arrow keys or `j`/`k`. Press Enter to preview the
   receiving agent, branch and directory. For this example, check that the
   target is `sessions/main` in the original checkout.
3. Press `y` to confirm, `n` to select another parent or `q` to cancel.
   The tree refreshes with `opwidth` selected. When the work is committed,
   pressing `m` on it will now send the handover directly to `main`.

This updates the local session link. The worktree stays at its existing
path, even if the old parent's name is part of it. Commits, edits, session
IDs and transcripts stay intact. Earlier messages can still mention the old
parent. Children of the moved session follow it in the tree. Future
`--wait-for parent` requests use the new parent. Existing waits keep their
original target.

The picker excludes the current parent, the child itself and its descendants.
For Git worktrees it checks the repository, branch names, subtree boundaries
and whether the new target contains the child's base commit. It repeats
these checks on confirmation. Changing the Git destination clears the old
merge marker. No merge or rebase runs when you press `P`. You can keep local
edits, but `m` still requires clean checkouts. Forks and independent sessions
only change the recipient of future conversation handovers.

In Herdr, let active turns finish first. If the child is still on its first
launch from an older version of the picker, exit that agent once before
moving it. Older launchers save their original link on exit.

#### Switching agents and cancelling

For `f`, `b` and `s`, a child using the same agent inherits the conversation
through a native fork. When you switch agents with `a`, the source agent writes a
handover. Review it for sensitive details before sharing it. The destination
starts a new conversation with that summary, the main and immediate parent
session references, and the working directory and Git context. The picker
doesn't copy the full transcript across agents. Both agents can still read
files according to their own permissions.

If Herdr reports the source as **Working** or **Blocked** during a cross-agent
`f`, `b` or `s`, press **`y`** to continue or **`n`** to cancel. On Android,
answer `y` and press Enter in the new workflow terminal. The source keeps
running. Its temporary fork can miss work in progress, so check the handover
preview before sharing it. The usual Git checks still apply, including the
clean checkout requirement for worktrees. A busy agent still blocks a
merge (`m`). Retry it when both agents are idle.

Both `n` and `N` skip the handover on creation, even across agents. The
picker stores the parent link locally. Codex uses one short setup turn to
obtain a new thread ID. Claude opens directly with `n` and receives the
introduction as its first message with `N`. Setup turns can count toward usage.

The first confirmation starts the workflow. Declining it starts no agent.
At the cross-agent handover preview, press `Enter` or type `n` to cancel.
The destination receives nothing and the picker stops before setting up a
new worktree or starting a merge. The source has already generated the
summary. In Herdr, Claude uses a temporary fork to avoid writing to the
open conversation. In same-terminal mode, Claude saves the turn in the source
conversation. Codex uses a temporary read-only fork. Agent turns can count
toward usage on each account.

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

#### Choose the worktree location

For `b` and `s`, the picker shows the proposed paths after you enter the
name and, for a subtree, the tracked directory. For example, branching
from `/work/rtlscout/deps/spire-hdl` with the name `to-mlir` gives you these options.

| Key | Child worktree |
| --- | --- |
| Enter or `e` | External, at `/work/rtlscout.spire-hdl.sessions/to-mlir`. This keeps the worktree outside the enclosing project. |
| `i` | Internal, at `/work/rtlscout/deps/spire-hdl/.worktrees/to-mlir`. |
| `c` | Custom parent directory. Entering `/scratch/dev` creates `/scratch/dev/to-mlir`. Relative paths start at the selected repository root. |
| `q` | Cancel before setup. |

For a location inside the selected checkout, the setup helper adds a local
Git `info/exclude` rule for the child directory if needed. It leaves tracked
`.gitignore` files alone. Recursive builds and searches may still visit the
child directory. Choose external if that could cause duplicate inputs.

This choice controls where the child works. The parent checkout and merge
target stay the same. A separate integration worktree for a detached HEAD
always uses the external location. Existing worktrees stay where they are.

**VS Code Source Control.** Open the individual worktree folder, such as
`to-mlir`, with **Git: Open Repository**. The enclosing `.sessions` directory
only groups worktrees. For a worktree inside your workspace, you can also
add its workspace-relative path to `git.scanRepositories` in the workspace
settings. To discover all linked worktrees of open repositories, enable
`git.detectWorktrees` in VS Code. See the [Git extension's discovery logic](https://github.com/microsoft/vscode/blob/main/extensions/git/src/model.ts).

#### Example

1. In a clean repository, select your current session and press `s`. Press Enter
   to keep the repository. Enter `parser` as the name and `src/parser` as the
   repository-relative directory. Press Enter for an external worktree.
   Review the commands and confirm with `y`.
2. Claude opens a fork on `sessions/parser`. The worktree root contains the
   contents of `src/parser`. Ask Claude to make, test and commit the change.
3. To try a variation, return to the picker, highlight `parser` and press `b`.
   Accept the current repository, name the branch `fast-path` and choose a location. Its context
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
3. Name the child branch `to-mlir` and choose a worktree location.
   If Git is on a named branch, that
   branch receives merges. For a **detached HEAD**, choose the destination
   as described below. This choice applies to both `b` and `s`.
4. Check the source commit, merge folder and worktree locations, then confirm
   with `y`. The agent sets up the worktree and opens `sessions/to-mlir`.

#### Choose where to merge from a detached HEAD

| At the integration prompt | What happens after confirmation |
| --- | --- |
| Enter or `y` | Create a new local branch at the current commit in the **original checkout**. Press Enter again for `sessions/main` or enter a different unused name. |
| `s` | Keep the checkout detached. Create or reuse a separate `.base-…` worktree on a `session-bases/…` branch for this parent session and commit. |
| `q` | Cancel without changing Git or starting an agent. |

With the default, `git switch -c` creates the integration branch at the
same commit. Pressing `m` later merges the child's commits directly into
that checkout. For a submodule, the enclosing repository can then show a
modified submodule. The picker leaves that pointer unstaged. A subtree
split with `--rejoin` can advance the integration branch during setup.

The child still gets its own worktree at the chosen location.
Existing sessions keep their saved merge destinations. Check **Merge into**
and **Merge folder** before pressing `m`.

#### What the agents do

Setup starts from the checked-out commit. With a Claude parent, a one-shot
Claude agent runs a temporary helper containing the displayed Git commands.
With a Codex parent, a read-only Codex agent reviews those commands. Only
after an explicit `APPROVE` does the picker run the fixed helper locally.

The helper creates `sessions/<name>` in the selected worktree.
Subtrees use `git subtree split --rejoin`, which
can add a history-only commit to the parent branch. The picker checks the
resulting branch, file tree and ancestry before opening the new session.

#### Ask the parent agent to merge a child

From the repository root, install the [merge-session skill](skills/merge-session/SKILL.md)
once for the agents you use.

```bash
mkdir -p ~/.claude/skills ~/.codex/skills
ln -s "$PWD/skills/merge-session" ~/.claude/skills/
ln -s "$PWD/skills/merge-session" ~/.codex/skills/
```

Start or resume the **receiving parent** after installation. Try asking it
“Which sessions are my children?” or “Preview the opwidth session merge.
Show me which checkout it would change.” For a full merge, try the following.

> Merge the opwidth session into yourself. Review its handover and diff,
> make any necessary adaptations, run the relevant tests and summarize
> the result here.

Use `/merge-session` in Claude or `$merge-session` in Codex to select
the skill explicitly. The current agent handles the review itself. It
doesn't have to go idle or open a second copy of its own conversation.
If `opwidth` is under `flowy`, ask `flowy` to merge it first. Then ask
main to merge `flowy`.

The agent uses these commands. You can also run them directly.

| Command | Effect |
| --- | --- |
| `list-sessions children` | List immediate children, session IDs, status and previously verified merges. |
| `list-sessions merge opwidth --preview` | Inspect the current merge plan without starting a handover or changing Git. |
| `list-sessions merge opwidth` | Request a temporary child handover for the current parent to review. Git stays unchanged. |
| `list-sessions merge opwidth --apply TOKEN` | Recheck both clean checkouts and apply the reviewed Git merge or subtree merge. |
| `list-sessions merge opwidth --verify TOKEN` | After testing, verify both original commits are in the clean target history and update the tree. Press `r` in an open picker. |
| `list-sessions merge opwidth --cancel TOKEN` | Discard the review and any pending handover. This leaves Git as it is. |

Replace `TOKEN` with the review token from the handover. Use the same token
to verify after resolving conflicts and completing the merge commit. A new
handover supersedes the previous review for that child. If the source or
target moves before application, review again. For independent conversations,
forks and commits already integrated, the parent summarizes the handover and
skips the Git steps.

For a Claude ↔ Codex merge, the tool first returns a private Markdown path.
Review that file yourself before telling the parent it may share the
handover. The parent then uses `list-sessions merge opwidth --share TOKEN`.
The report is removed on sharing, cancellation or replacement.

All commands support `--json`. The CLI identifies the caller through Herdr
or a session ID supplied by the agent environment. If neither identifies
the caller, add `--parent FULL_SESSION_ID` to each command. A known parent
cannot be overridden. Outside Herdr, status is unknown, so check that the
child has finished. Use the full child ID if two names match.

#### What happens when you press `m`

Select the child and confirm the proposed merge. The recorded parent
determines the receiving agent, regardless of the `a` setting.

1. **Child handover.** The child summarizes objectives, changes, key files,
   design decisions and rationale, failed approaches, tests, limitations and
   integration recommendations. Claude runs with tools disabled. Codex
   uses a temporary read-only fork. If the agents differ, review the
   handover and confirm sharing it with the parent.
2. **Parent review.** The picker checks the merge plan again. It stops if
   the handover fails, is empty or the plan has changed. The parent agent
   compares the summary with its own objectives. When both sessions use
   the same agent, it can also consult the child's last 12 text turns and
   full transcript. If the parent transcript is missing, the picker forks
   the child in the parent directory for a same-agent merge or starts a
   fresh conversation with the parent's agent for a cross-agent merge.
3. **Integration and validation.** For Git changes, the parent agent reviews
   the diff, runs `git merge --no-ff` or `git subtree merge` if safe, handles
   conflicts and runs relevant tests. Plain forks, independent sessions and
   commits already in the target history skip the Git merge.
4. **Parent summary.** The parent records decisions, lessons learned, verified
   results, remaining risks and next steps in its reply. The conversations
   stay separate. The picker removes the temporary handover and excerpt
   files when the parent exits or the prompt to an existing tab returns.
   For Git merges, it checks the target history and shows the verified
   commit in the tree and preview. In Herdr, a reopened parent can stay
   open after it goes idle. Press `r` to refresh the picker. If Herdr cannot
   report the agent state, the tool checks the merge when the agent exits.

Git actions require clean checkouts. Commit changes in the child
before merging. The picker checks both checkouts and stops if either tip
changes during confirmation. It leaves branches and worktrees in place.
If interrupted, check the displayed locations for partial Git operations.
After a successful setup, a pending row lets you retry the fork with Enter.

Session links are local JSON files under `$CLAUDE_CONFIG_DIR/list-sessions/`
(default `~/.claude/list-sessions/`). The picker uses this directory even on
Codex-only systems. Links contain agent names, IDs, paths and Git metadata.
Older links without agent names belong to Claude.
Only children created through this picker have a recorded merge destination.

## Development workflows

Start with `list-sessions -i` and press `t` to see the tree. Select the
session you want to branch **from**. When you're ready to bring the work
back, select the **child** and press `m`. Each merge goes up one level.

| I want to… | Key | Where the work happens |
| --- | --- | --- |
| [Use Codex for implementation and Claude for review](#cross-agent-mlir-workflow) | `a`, then `b` or `f` | Choose a different agent for each child |
| [Build independent features](#parallel-feature-development) | `b` | One full checkout per feature |
| [Compare alternative solutions](#competing-experiments) | `b` | Separate checkouts starting at the same commit |
| [Work on one component](#component-development) | `s`, then `b` | A tracked directory becomes the root of its own checkout |
| [Investigate a question](#side-investigations) | `f` | A separate conversation sharing the parent's files |
| [Start with fresh context](#independent-sessions) | `n` or `N` | Same files, optional parent IDs, no inherited conversation |

### Independent sessions

Use **`n`** for an independent opinion. The launcher leaves the parent
relationship out of the agent's opening context. Use **`N`** for work
that needs coordination. You can review the opening message before
confirming. It identifies the new session, its immediate parent and the
main session, and explains how to wait for the parent in Herdr. The agent
waits for your task. Neither option copies the parent's prompts, answers
or handover.

Both share the existing files and your agent's usual permissions, project
instructions and memory settings. The local link is still available to
`list-sessions`. Omitting IDs reduces hints about earlier work but cannot
prevent an agent from discovering other sessions through tools or files.

1. Highlight the session whose files you want to work on, for example
   `to-mlir`. Optionally press `a` to switch between Claude and Codex.
2. Press `n`, name the session `translator-tests` and confirm. Give the new
   agent a self-contained task, such as “Write tests for the MLIR translator
   using the public specification and report any discrepancies.”
3. Reopen the tree with `t`. Select `translator-tests [independent]` and
   press `Enter` to continue or `m` to send its findings back to `to-mlir`.
   Cross-agent merges still ask you to review the handover before sharing.

For a coordinated review, press `N` instead and name the child `review`.
It appears as `review [independent+ids]`. Ask it to “Wait until my parent
is idle, then review the translator against the specification without
editing files.” The wait starts only when requested.

**Edits are visible immediately** in the shared directory, even if you never
press `m`. For a review without edits, ask the agent to leave files unchanged.
Use `b` when you need a separate checkout.

### Cross-agent MLIR workflow

1. From `rtlscout/deps/spire-hdl`, run `list-sessions -i`. Select your local
   Claude development session, or press `u` to include sessions from parent
   directories that visited this checkout. Use `-ai` to search all projects.
2. Press `a` until the footer shows `child [Codex]`, then `b`. Choose
   `spire-hdl` as the repository and name the branch `to-mlir`. Press Enter
   for an external worktree or `i` for an internal one. If detached,
   press Enter twice to receive merges on `sessions/main` in `spire-hdl`.
   Confirm the plan and review the handover. Approve sharing to create the worktree
   and open Codex there. Ask Codex to implement, test and commit the translator.
3. Return to the picker and open the tree with `t`. Highlight `to-mlir`, press `a` for
   Claude, then `f`. Name the fork `architecture-review` and approve the
   handover. Ask Claude to review without editing. A fork shares the files
   in the translator worktree.
4. Select `architecture-review` and press `m` to bring its findings back to
   Codex. This step only transfers knowledge. Address the review and commit
   any changes in `to-mlir`.
5. Select `to-mlir` and press `m`. Review the proposed Git merge and the
   Codex handover. Claude resumes the original parent to integrate and test
   the work in the displayed merge folder.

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
   Enter `src/evaluator` as the tracked directory and choose a location. Its contents become the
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

Set `CLAUDE_CONFIG_DIR` to change the Claude configuration directory.

For Codex, the picker scans `$CODEX_HOME/sessions/**/*.jsonl` (default
`~/.codex/sessions/`) and reads the thread ID and launch directory from
`session_meta`. It uses titles from `session_index.jsonl` when available
and falls back to the first user prompt. It skips archived sessions,
internal subagents and older records without a usable launch directory.
Previews use conversation messages and omit tool output and reasoning.

Both transcript formats are internal and can change. The CLI integration
was checked with Claude Code 2.1.352 and Codex 0.179.0.

## Tests

Run `python3 -m unittest -v`. The tests use temporary repositories, real
Git commands and stand-ins for both CLIs. They require no model credentials.

## License

MIT — see [LICENSE](LICENSE).

# Sessions for Android

An Android 9+ client for the same Claude Code and Codex sessions and Herdr
tabs you use on your computer. It connects over SSH and runs
`~/.local/bin/list-sessions-mobile` on the computer. The helper speaks JSON
over that connection and exits when you disconnect. No separate web service
or Collie credentials are needed.

## Set up the computer

Use the account that runs Herdr. Start Herdr with at least one workspace.
Install both executables from the same checkout. From the repository root,
run the following for a new installation.

```bash
mkdir -p ~/.local/bin
ln -s "$PWD/list-sessions" ~/.local/bin/list-sessions
ln -s "$PWD/list-sessions-mobile" ~/.local/bin/list-sessions-mobile
```

If you already have a link to `list-sessions`, keep it and add the second
link. The helper needs Python 3.8+, Git, the Herdr CLI on PATH or in
`~/.local/bin`, and access to your Herdr socket. It uses the default Herdr
server unless the SSH environment sets `HERDR_SOCKET_PATH`. Check discovery
from another terminal with a read-only request.

```bash
printf '%s\n' '{"op":"workspaces"}' | ssh user@host '~/.local/bin/list-sessions-mobile'
```

### Reach the computer from Tailscale

Turn on Tailscale on the phone and try `user@computer:22` first. Use the
computer's Tailscale DNS name or IP address. If Collie runs on that computer,
you can reuse its hostname without the `https://` prefix or URL path.
Collie and Sessions can use different ports over the same Tailscale connection.

Even in userspace mode, [Tailscale can forward incoming TCP to the same
local port](https://github.com/tailscale/tailscale/blob/v1.104.1/wgengine/netstack/netstack.go#L1675-L1679).
`tailscale serve status` lists explicit mappings. A missing entry for SSH
doesn't mean port 22 is unavailable. If a fingerprint or login prompt
appears, the phone has reached SSH. If the connection times out, check the
tailnet access policy and SSH listener first.

#### Optional alternate port

If you specifically need a different port, you can use a private
[Tailscale Serve TCP forward](https://tailscale.com/docs/reference/tailscale-cli/serve).
Only enable this if other devices permitted by your tailnet policy should be
able to reach the computer's SSH login. Review the policy first. Forwarding
to localhost also affects how sshd sees the connection's source address.
The app can control shells with the full privileges of the SSH account.

```bash
tailscale serve status
# Optional, only on an unused tailnet port
tailscale serve --bg --tcp=2222 tcp://127.0.0.1:22
tailscale serve status
# To remove just that forward later
tailscale serve --tcp=2222 off
```

For a user-level daemon, pass `--socket=/path/to/tailscaled.sock` before
`serve`. Keep this private to the tailnet. Never expose the helper directly
on a network or use Funnel for it.

## Connect from the phone

1. Install the signed `Sessions.apk` on Android. Enable Tailscale.
2. Enter `user@hostname:port` in **SSH address**. Port 22 is the default.
3. Use your SSH password if your server accepts it. Alternatively tap
   **Get this phone’s public key** and install that public line as a separate
   entry in your account's `~/.ssh/authorized_keys` through a trusted login.
   Keep the password blank for device-key authentication. The private key
   stays in the [Android Keystore](https://developer.android.com/privacy-and-security/keystore).
4. Compare the fingerprint before accepting. Check the SSH server's public
   key directly on the computer. The app prefers ECDSA P-256 and also
   supports RSA with SHA-2.

   ```bash
   ssh-keygen -lf /etc/ssh/ssh_host_ecdsa_key.pub
   ssh-keygen -lf /etc/ssh/ssh_host_rsa_key.pub
   ```

On first use, connect once with **Password** blank to enable
automatic reconnect with your device key. When you reopen the app or the
SSH connection drops, Sessions tries to reconnect to the pinned host.
Choose **Host → Disconnect** to clear saved drafts on the phone and stay
disconnected until you connect manually.
Password logins still require the password each time a new connection opens.
The app does not save passwords. A changed host key stops the connection.
Verify the change independently before using **Forget saved host key**.
Remove the device's public key from the server to revoke access if your phone
is lost. The app doesn't support jump hosts, browser-based SSH login or
interactive multi-factor prompts.

Sessions remembers the last workspace, Tabs or Sessions list, search,
folder filters, open pane and reading mode for the SSH address. It restores
the scroll position where possible. If the pane closed or its occupant
changed, choose a pane from Tabs. Reconnecting never resends input or
launches an agent. Check the pane before repeating an interrupted action.

## Use your workspace

- **Tabs** lists open tabs and their panes, including shells. Tap the workspace
  name at the top to change workspaces.
- On **Tabs** or **Sessions**, tap **＋ New** and choose Claude, Codex,
  Terminal or the interactive picker. Tap **▾** beside **Working directory**
  to see previous folders on this SSH host. Recent phone launches come
  first, followed by Claude and Codex history, linked worktrees and open
  Herdr panes. Closed sessions count too. The picker skips missing folders.
  Type any part of a path to filter the list, or enter a new path directly.
  Check the full path, edit the tab name and tap **Open**. The next launch
  defaults to your last successful choice. **Sessions → Folder** offers the
  same dropdown for filtering the session tree.
- Tap a pane to read it. **Switch** moves between panes. Selecting a pane
  on the phone leaves desktop focus
  alone. Use **••• → Show on desktop** to focus the tab there. The menu also
  renames a tab, splits a pane or closes it after
  confirmation. Closing a pane ends that terminal on the computer too.
- Unsent text in **Message or input** survives app switches and reconnects.
  Sessions encrypts drafts on the phone with an Android Keystore key and
  restores each draft only for the same host, workspace, pane and session.
  If the key is unavailable, new drafts stay in memory only. A successful
  **Send** or **Paste** clears the submitted text and keeps newer edits.
  The app never submits a draft automatically.
- **Send** submits a prompt to an idle agent or runs a line in a terminal.
  **Paste** enters text without adding Enter. Use the scrollable key bar for
  approvals, blank answers, navigation and interrupts. Read the prompt first.
  Tapping **Tabs** or disconnecting keeps the remote processes running.
- **Sessions** shows Claude and Codex history grouped by parent, including
  branch names and Git integration badges. Green **✓ MERGED** rows have
  the current child commit in the recorded target. **✓ IN** names the
  branch in the original checkout if it contains the commit instead.
  Yellow **+ NEW COMMITS** marks unmerged commits, including the first one.
  Yellow **! DIRTY** marks staged, unstaged or untracked changes in the
  checkout, even if its commits are already merged. Sessions sharing a
  checkout share the warning. Tap **Refresh** to update these badges.
  Search by name, ID, directory or badge text. **Folder**
  limits results to a project and can include parent sessions that visited
  that checkout. **Refresh** reloads the tree after a workflow.
- **✓ COMMITTED** shows direct commits attributed to the session.
  **≈ COMMITTED** means some attributions come from transcript reports.
  Tap the session to see the hashes and checkouts. Enable [commit
  tracking](../README.md#track-commits-in-shared-checkouts) on the computer.
  Update the app and reconnect to see these badges on the phone.
- Select a session and choose **Open session** to return to its running pane
  or resume it. **New child session** lets you choose a branch, subtree,
  fork or independent session, then Claude or Codex. Complete the normal
  picker prompts in the new tab. Use **Merge…** for the handover and review.
  An existing idle parent can receive the review in its own tab.
  **Reparent…** previews the new destination and requires confirmation.

### Activity dashboard

Tap **Stats** in the bottom bar. Pick **Today**, **7 days**, **30 days**
or **All time**. Tap **All projects** or a project in the ranking to drill
down. **Refresh** checks for changes. The app remembers your last filters.

Tap **Messages**, **Commits**, **Prompt time** or **Agent time** to change
the bar chart and calendar. Tap a bar or calendar square to inspect its
value. Scroll down to compare Claude and Codex, see peak concurrency and
overlap, and find worktrees with unmerged commits. The hourly chart uses
amber for Claude and blue for Codex.

The computer calculates the report from local session logs and Git history.
The phone receives aggregate activity, project paths and worktree names.
Time figures are estimates. See [how the metrics work](../README.md#activity-dashboard).
If Stats is unavailable after upgrading, update both computer executables
from the same checkout and reconnect.

### Reading a session on a phone

- Tap a web link to open it in your browser or another app that handles it.
  Chat supports Markdown links, including links in tables. Visible HTTP,
  HTTPS and `www.` addresses also work in Live and History.
- **Chat** opens by default when Herdr identifies a Claude or Codex session
  and its saved conversation is available. Prompts and replies wrap to the
  phone width. Markdown tables have aligned columns and wrapped cells.
  Swipe wide tables and code blocks sideways or tap **Copy** for the
  original text. Very large tables fall back to plain text to limit
  memory use. This view shows
  up to 40 recent messages and leaves out tool calls and terminal controls.
- A new session can start in **Live**. Send your first message there.
  Automatic mode switches to **Chat** once the agent saves a message and
  Herdr reports its session ID. New Codex tabs use `--no-daemon` when
  available so the session ID goes to the tab that opened it.
  If Herdr has no ID, the Linux helper checks for a single saved conversation
  and its matching writer lock open in that tab's Codex process. It stays in
  Live if it can't identify the conversation.
- **Live** shows the current screen, including tool progress, prompts and
  the key bar. It keeps the desktop columns and colors. Swipe sideways for
  wide lines. Shells and panes without a matching transcript open here.
  In automatic mode, a blocked agent also opens here for approval.
- **History** shows up to 400 lines of terminal scrollback. Use it to
  inspect build errors and other output missing from Chat.
- **A−** and **A+** adjust the type size separately for Chat and the terminal.
  Scroll up to pause following new text. Tap **↓** to return to the latest.

Install the update over your existing app to keep its SSH key. Reconnect
after updating the computer's `list-sessions-mobile` helper. Older helpers
provide plain terminal output only. The app polls while open, so Chat can
lag behind Live while the agent writes its transcript.

## Build from source

Use Linux, JDK 17, Python 3, curl and the Android SDK with platform 35 and
build-tools 35.0.0. Set `JAVA_HOME` and `ANDROID_HOME`, then run
`./android/build.sh`. The script fetches the pinned
[JSch SSH library](https://github.com/mwiede/jsch) from Maven Central and checks
its SHA-256 digest. It signs and verifies `android/out/Sessions.apk`.

Keep `android/out/local.p12` and `android/out/local.pass` private and backed
up for future updates. Share only the APK. You can supply a signing keystore
with `SESSIONS_KEYSTORE` and `SESSIONS_STOREPASS`. Run `python3 -m unittest`
from the repository root for the CLI and bridge tests.
After building the app, run `./android/test/run.sh` with Maven and unzip
installed for the Robolectric UI tests. The first run downloads the
Android test framework.

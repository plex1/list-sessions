---
name: wait-for-agent
description: Defer a task in the current Claude or Codex session until a parent, main session or another named agent goes idle in Herdr. Use when the user asks to wait for another agent before reviewing, testing or continuing work, or to inspect or cancel that wait.
---

# Wait for another agent

Use the local `list-sessions` command inside the requesting agent's Herdr tab. Keep the deferred task and the user's constraints in this conversation.

- For the immediate parent run `list-sessions --wait-for parent`. For the root use `list-sessions --wait-for main`.
- For another agent use `list-sessions --wait-for to_mlir`, substituting its exact linked name, session ID or Herdr pane ID as a single quoted argument. If ambiguous, ask for the intended session. Never guess from the directory.
- To check or cancel this session's wait use `list-sessions --wait-status` or `list-sessions --cancel-wait`. Cancel a superseded wait before replacing it.

The command starts its own background process. If it reports `waiting`, briefly confirm the target and deferred task, then end the turn so this agent can become idle. Leave the tab open. No polling turns or additional background scripts are needed. If access to Herdr's local socket is blocked, use the environment's normal permission flow for that command. Report any failure to register.

The watcher sends a single readiness notice to this same session after the target stays Idle or Done for five seconds and the caller is idle. A target that is already idle qualifies. A blocked agent does not qualify. A closed or replaced session stops the wait.

On the readiness notice, check the latest user instructions and the current state of the work. Idle indicates a pause, not successful completion. Resume only the outstanding task the user requested. Honor read-only requests. Do not send prompts to the watched agent, copy its transcript or perform an unrequested merge.

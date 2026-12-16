# .kaif/hooks — the optional refresh-hooks module

The context-refresh canon (AGENT_GUIDE.md → "Context refresh") is a **markdown ritual — complete
and self-sufficient on its own**: four triggers, the two-part witness (marker + acceptance
quote), the judge hunt. This module is the OPTIONAL second contour on top of it: on agent
systems that support lifecycle hooks, the same triggers become **mechanical injections** the
session cannot forget. A deployment without hooks is not degraded and never reddens for
lacking them.

## What ships here

### Codex installation and update

Both project tasks include `wire-codex-hooks` when Codex is selected. Execute
`node .kaif/kaif-core.mjs wire-hooks --codex`, then checkpoint the item. Existing project
handlers are preserved. Review the project registrations in Codex Settings > Hooks. In a
new chat use `node .kaif/hooks/context-window.mjs --alive` to check observed execution.
Use `--measure` for current-thread usage. At 75/80/85/90/95 percent of the reported window
the actions are warning, logical cut, soft closure, expedited soft closure and forced closure.
An interactive Stop between the logical-cut and soft-close thresholds starts soft closure. A new
instruction from the owner can finish its turn and preserves the handover in progress.
Starting a handover or ending the turn ends that allowance. Synthetic prompts cannot grant it.
An explicit stop still pauses the thread, and automatic compaction is still refused.
The first measured 75% ends automatic canon refresh for that thread, including after a later
prompt or compaction. Explicit owner refresh commands continue to apply. During an expedited
handover the test and STATUS guards leave the work to the closing skill. Pending tests stay in
`.kaif/test-debt.json` and go in the handover. Once the handover is saved, the Stop guards let
the current thread finish.
At the closing threshold, `PreToolUse` makes room for the handover by refusing ordinary work
until the closing ritual starts. During expedited closure the same guard lets through the
handover operations. The auto-only `PreCompact` hook refuses a native automatic compaction
request if it still arrives. It records an incident if no handover was saved. Treat any
observed compaction before handover as a failed run and continue in a new chat.
Autonomous continuation uses the thread-scoped arm/disarm commands in the autoloop skill.
The [Codex hook contract](https://learn.chatgpt.com/docs/hooks) defines Stop continuation.

On Windows, if a standalone `hooks/list` reports `untrusted` after approval in VS Code, send one
`hooks/list` with both spellings of the same workspace in `cwds` (for example `d:\work\project`
and `D:\work\project`). Compare the project registrations and their `currentHash` values. If the
hashes agree and trust differs, open the smoke-test thread in the workspace with the approved drive
letter spelling and run `--alive` there. Record the trust counts and the live `--alive` outcome
individually. For a genuinely unapproved registration or a changed hash, review it in Codex
Settings > Hooks. Approve hooks only through Codex.
When launching a fresh Codex CLI from inside another Codex thread, omit the outer
`CODEX_THREAD_ID` in the child process environment so the child uses its own thread identity.

### Work-area knowledge

When a project uses recurring work areas, register their notes or indexes and entry operations in
`.kaif/kaif.json`. A notes file may have any project-relative name. For example:

```json
{
  "workAreas": {
    "qa": {
      "notes": "docs/qa/knowledge.md",
      "operations": [
        { "tool": "Bash", "input": "\\bnpm run qa\\b" },
        { "tool": "mcp__qa__run_case" }
      ]
    }
  }
}
```

Match the lifecycle event's `tool_name`. Codex `apply_patch` also matches the `Edit` and `Write`
names used in hook matchers. The optional `input` regular expression tests the shell
command or the JSON of another tool's arguments. Paths also match with forward slashes on Windows.
For shell tools, specify an `input` regex for the work command. Register operations that start
work in the area. Native file-edit tools can update a registered
notes file while the area's work is held. When a patch also edits operational files, submit the
notes update as its own patch. Keep shell-based notes editors outside the operation patterns.
Link to the same notes from the external map's work entry, and use the internal map for component
relationships and invariants. Put verified facts, run references and reusable commands in the notes.
Component `NOTES.md` remains a valid choice when the project already uses it.

Run `node .kaif/kaif-core.mjs wire-hooks --codex` for Codex or `node .kaif/kaif-core.mjs wire-hooks`
for Claude Code and review the registrations in the client. A project with areas gets the checks on
`SessionStart`, `UserPromptSubmit`, `PreToolUse`, `PostToolUse`, `SubagentStop` and `Stop`. A subagent's read belongs to
its own context. In Codex, `PostCompact` also resets reads for spawned threads. Their open checks
are visible at the parent session's handoff. Keep the tool coverage of each client in mind.

- `node .kaif/hooks/work-area-knowledge.mjs list` prints the paths and the triggering operations.
  `/resume` can show the index without loading every notes file.
- Run `node .kaif/hooks/work-area-knowledge.mjs read qa` before the first matching call. The gate
  prints the command with `--session` when necessary. Reading exposes the notes to the agent and
  stamps their digest for this session. Long notes are displayed in bounded chunks. Follow each
  printed continuation and confirm the last part to receive the read receipt. A changed note
  or a compaction requires a fresh read.
- After a call, record the result of the knowledge check before handing work back. Use `found qa`
  with the new fact as it should appear in the notes. Add the fact and its evidence in the same turn,
  then run `record qa` with that evidence reference. The gate checks the change, the new fact and
  the cited reference. Use `repeat qa` with a reason when the work confirms what is already
  recorded. After `found`, the next matching operation and normal handoff wait for documentation.
- `pending` lists open checks, and `pending --current` limits the list to the current session and
  its workers. Preserve the current list in `STATUS.md` if an urgent closure is required.
  In Codex, an explicit stop leaves the open check in session state. Forced handoff with remaining
  checks requires the printed area and notes paths to be in `STATUS.md`. Use `--defer-knowledge`
  with the Codex force handoff command or `work-area-knowledge.mjs defer` in Claude Code. The next
  session lists the carried debt with its original session ID. Close it before running another
  operation in the same area, using the session ID shown by the gate. An unrelated area can be
  worked on and handed back on its own.

All commands accept the session ID through the client's environment or `--session <id>`. With an
explicit ID, put `--session <id>` after the area name, or immediately after `pending` or `defer`.

| Script | Event (Claude Code) | Predicate (anti-noise) | Repeats? | Action |
|---|---|---|---|---|
| `session-start-refresh.mjs` | `SessionStart`, matcher `compact\|clear` | none — compaction is itself rare | one order per compaction or clear | injects the ORDER to re-read the re-read core + stamp the witness |
| `prompt-refresh-timer.mjs` | `UserPromptSubmit` | marker age > 60 min (`--minutes N` to override) | on EVERY prompt until the marker is re-stamped — the marker is the only off switch | injects the refresh order; silent while the marker is fresh |
| `stop-status-guard.mjs` | `Stop` | dirty worktree OR a commit within 3 h, AND STATUS.md untouched > 3 h (2.9: the reason names which) | **once per session** — the only suppression window in the module | soft block: update STATUS.md or say why nothing changed |
| `prompt-resume-word.mjs` (2.7, epic RS) | `UserPromptSubmit` | the prompt's FIRST word is `resume` / `/resume` / the Russian shorthand of it — the owner's leading word (`AGENT_GUIDE.md` → "A leading skill word is an order"); the same word mid-sentence is prose and never fires; an imperative before it (`run resume`, its Russian mirror) is still the order, the Russian noun as a heading with a colon is prose (2.8) — any other first word from the family fires, including a file named `resume.log`: one extra entry ritual is the named price. **2.8, epic OW:** a leading `stop` (or its Russian word) → the order to stop in this turn — an amplifier of "The owner's word mid-turn": a hook firing on a message typed mid-turn is observed on one system, promised by none | on every message that opens with the word — each one is a separate order | injects the ORDER to run `/resume` in full before the rest of the message, or the ORDER to stop; silent on every other prompt and on an event without a `prompt` field |
| `clock-now.mjs` (2.10, epic PT) | `UserPromptSubmit`; `PreToolUse`, matcher `Write\|Edit\|MultiEdit` | prompt: none — one short line is the point; write: the tool input holds a time placeholder (below) | on every prompt; on every write that holds a placeholder | prompt: one context line with the machine's local moment, and — on the owner's OWN prompt (not a task notification, a harness text or a subagent's hand-back) — the presence mark `.kaif/owner-presence.json`, by which the contour lifts its quiet hours for `contour.ownerActiveMinutes` (2.10, #193); write: `updatedInput` with the placeholders filled by the clock — no permission decision, never a stop; silent on a write without a placeholder |
| `stop-farewell-capture.mjs` (2.10, epic PT) | `Stop` | the turn ran `/end-chat-soft` or `/end-chat-force` (a Skill call or the owner's slash command), and this closure has not written yet | once per closure — a later stop of the same closure (another Stop hook blocked) writes nothing | writes the turn's last message WHOLE into `FAREWELL_MESSAGE_FROM_THE_PREVIOUS_CHAT.md` at the project root (temporary file + rename); never blocks, never speaks |
| `subagent-preamble.mjs` (2.10, epic PT) | `PreToolUse`, matcher `Agent\|Task` | the launch carries a task without the preamble's marker | once per launch — a second pass over a marked task changes nothing | `updatedInput` with a marked preamble in front of the subagent's task: read step 1 of `/resume` (read from the skill, existing files only), quote one canon line first in the report, no nested subagents, no commit, no push; one journal line in `.kaif/subagent-preamble.jsonl` — no permission decision, never a stop |
| `context-window.mjs` (2.10, epic PT) | `UserPromptSubmit`; `PostToolUse`, matcher `*`; `PreToolUse`, matcher `Skill` — the closing gate: `/end-chat-soft` · `/end-chat-force` below `closePct` without `owner: «…»` in the skill's args is denied with the measured share; by hand — `node .kaif/hooks/context-window.mjs --measure` (exit 0 may close · 1 too early · 2 nothing to measure), the closing skills' step 0 where the agent system withholds the project's hooks | the session's used share of the window — the last main-thread usage of the transcript against the window size — reaches a step; Claude defaults 75 · 80 · 85 · 92 (decision №161), Kimi defaults 70 · 75 · 80 · 90 of Kimi's compaction point (decision №167) | once per notice step; under Kimi the closing refusal repeats on EVERY ordinary call until closure is entered, re-arms on a new owner prompt; soft never satisfies force and post-force ordinary work is refused | one `additionalContext` line for the current system: warning, logical cut, soft closure, then forced closure; after Kimi force only STATUS/FAREWELL, date and git/commit handover commands pass; state in `.kaif/context-window.json` |
| `knowledge-moment.mjs` (2.10, epic MM) | `UserPromptSubmit`; `PostToolUse` and `PostToolUseFailure`, matcher `*` | STRONG moments speak at once — the owner's own prompt (a background task's notification is not), a failed tool call, a Read of a knowledge document (maps, `STATUS.md`, `EXPERIENCE.md`, `HOUSE_RULES.md`, `plans/`, `researches/`), the first touch in a session of a file whose component has `NOTES.md`, the first Read in a session of a project source file — a config file (`package.json`, `*.yaml`, `*.toml`) is not one, a generic name (`index`, `utils`, `main` …) is looked up by its full path only (the docs that name it are quoted — «does the code say the same?»; named nowhere — «before you answer, add one line to the map»); every other tool result adds weight 1, and the hook speaks at 12 | per moment; the weight resets after each line; component notes — once per session | one `additionalContext` line: write what you understood into the project document where it lives, in this turn — never a block, never a stop, never a document body; state per session in `.kaif/knowledge-moment.json` |
| `test-after-code.mjs` (2.10, epic HC) | `PostToolUse`, matcher `*`; `Stop` | a write of a product file (the project's kinds in `.kaif/kaif.json` → `testHook`, else a source file, configs excluded); a shell command that is a RUN of its kind clears it — a build, a linter, `--check`, `--help`, a heredoc body never do | per write; the stop is refused once per debt signature, a repeated stop with nothing new written passes | the order «run it before you stop», the list of what was not run; state in `.kaif/test-debt.json`; `--waive "<why>"` · `--status` · `--selftest` |

**Kimi Code (2.10, adapter criterion 37).** `kimi-config-fragment.toml` wires the full KAIF set into Kimi's
user-level `config.toml`: plain prompt context, pending refresh after observation-only events, Stop blocks,
Kimi usage and window size, knowledge queued to the next prompt, wire-based farewell, and a detached voice on
`PermissionRequest`. Kimi has no documented `updatedInput`; clock writes and subagent launches use an explicit
retry with the corrected content. `kimi-permission-call.mjs` accepts `KAIF_VOICE_FILE_TOOL` or
`.kaif/kaif.json` → `contour.voiceFileTool`; quiet hours hold and voice errors fail open. The adapter
`framework/adapters/kimi-code.md` carries the contract and no-sound checks. Kimi's matcher is an unanchored regular
expression and an invalid one (`*`) silently matches nothing, so a Kimi entry for every tool has no matcher — the
build refuses a fragment Kimi would never fire (guard 5zb). Under Kimi the window steps count against Kimi's own
compaction point (0.85 of the window or 50 000 before its end, `[loop_control]` of its config), not the whole window.

**Wiring Kimi Code — one dispatcher per user (2.10).** Kimi reads hooks only from the user-level `config.toml` and runs a
command from the session folder, so `node .kaif/hooks/x.mjs` warns in every other folder and finds nothing from a subfolder.
Run `node .kaif/kaif-core.mjs wire-hooks --kimi`: it copies `kimi-hook.mjs` to `<Kimi home>/kaif/` and writes the fragment's
entries with every command routed through it, between two marker lines a repeat run rewrites (a hand merge of the fragment is
replaced; the owner's own lines stay in place; a timestamped backup first; `kimi doctor config` validates before the swap). The
dispatcher walks up from the session folder to `.kaif/kaif.json` and runs that project's own script with the same input — a
folder without KAIF, or with `"hooks": "off"`, stays silent. `node .kaif/hooks/kimi-hook.mjs --selftest` proves it. By Kimi Code
2.7.2 source, the `Stop` continuation opens in a session that stays alive (TUI, an editor over ACP, `kimi web`); `kimi -p` keeps
it only while other work is pending (a turn, a goal, a cron fire, a background task), and a turn ending with a queued request runs
no `Stop` at all.

Design rules baked in (they are canon requirements, not preferences): every hook carries a
predicate, or names why it needs none, and the table above says which; a suppression window
exists where repeating would be noise (`stop-status-guard.mjs` fires at most once per session) and is absent ON
PURPOSE where repeating is the point — a reminder that goes away unobeyed teaches that it can be
ignored, so the timer repeats until the marker is re-stamped, and every message that opens with
the resume word is a separate order; injections are ORDERS to re-read, never document bodies
(the output cap is 10 000 characters, and pasting docs would spend the context the refresh
restores); `stop-status-guard.mjs` blocks at most once per session, while Kimi's context-window closure gate repeats by design until closure
is entered (bugs/150) — no hook of this module stops the agent on the owner's word (2.9: the two that did are retired — "Retired in 2.9" below). A hook never breaks the session: on any internal
error it exits 0 silently.

**The hooks judge the project, not the folder the agent went into** (2.9, epic HK; origin ticket #94). The event's `cwd` follows
every `cd` of the agent, so the refresh marker, `STATUS.md` and git are read in the PROJECT ROOT — the nearest folder above `cwd`
(itself included) that holds `.kaif/kaif.json`; with none, `cwd` itself. Every order names the marker by its full path, so the agent
stamps it where the hook reads it. A marker whose `at` lies more than two minutes in the future is no witness — the timer speaks.
The session-start order follows the event's `source`: `compact` → "compacted" and trigger `compaction`, `clear` → "cleared" and
`ritual:/clear`, a start, a resume or no source → "(re)started" and `ritual:session-start`. The root search runs only once the
script is started: the Claude Code fragment names it through `${CLAUDE_PROJECT_DIR}`; the other systems' samples start it by the
relative path `node .kaif/hooks/…`, and whether those systems launch a hook from the project root or from the agent's current
folder is NOT verified — a launch from a subfolder would not find the script at all.

## Wiring — the task wires it, the owner can opt out

**On Claude Code the hooks are wired for you** (2.9, epic SW; origin issue #115 — the KAIF owner's rule: what KAIF delivers is
wired, with no question to the project owner). The install and update tasks tell the agent to run
`node .kaif/kaif-core.mjs wire-hooks`: it merges the `hooks` object of `settings-fragment.json` into `.claude/settings.json`
additively — the owner's own entries and their order stay, a script already wired for its event (there or in
`.claude/settings.local.json`) is left alone, a repeat run changes nothing, an unparseable file is left untouched with a warning.
The write is the agent's and OPEN to its harness, never hidden inside `update`: Claude Code protects `.claude/` and may ask the owner
or refuse; a refusal is recorded in the task, and the owner gets the same one command. `node .kaif/kaif-core.mjs check` names a
delivered hook that is not wired. To opt out: `"hooks": "off"` in `.kaif/kaif.json` — nothing is written then (entries wired
earlier are removed by hand). The other systems below — and Claude Code by hand — are wired this way:

**Wired is not running — the agent system decides** (KAIF 2.10, origin session 101): Claude Code runs a folder's hooks — and loads its
skills and `CLAUDE.md` — only after the owner trusts the folder: the window «Trust this folder in Claude Code?» → «Trust folder» (vendor:
«Claude Code checks workspace trust before it runs any hook from a settings file», code.claude.com/docs/en/hooks). A session started in an
untrusted folder gets none of them, and nothing in it says so; `node .kaif/hooks/context-window.mjs --alive` does — exit 1 names the
owner's action. Headless runs (`claude -p`, the SDK) «treat the folder as trusted», so a probe through them stays green while the owner's
panel is dark.

**Retired in 2.9 — the two hooks that stopped the agent on the owner's word** (origin ticket #144; the KAIF owner's verdict on the
field, rendered from Russian: remove this from KAIF entirely — "I don't like that you stop on this"): `pretool-owner-word.mjs`
(2.8, `PreToolUse` — refused the next tool call after a mid-turn word) and `stop-owner-answer.mjs` (2.9 pre-release, `Stop` — demanded
a last "next step" arrow line and resumed the turn) are no longer shipped. The update removes an untouched copy of each; `wire-hooks`
REMOVES their entries from `.claude/settings.json` (the owner's other entries and their order stay, the values proven before the
write); `check` names an entry still running one of them — in `.claude/settings.local.json` too, which the machinery never edits —
with the command. Where the harness refuses that write, the hook no longer stops anyone: its script is gone, `node` exits 1, and
Claude Code treats any exit code but 2 as a non-blocking error — but it prints a `<hook name> hook error` notice in the transcript
(on `PreToolUse`, at every tool call; vendor hooks reference, read 2026-10-16), so give the owner the command and let him run it.

1. Open the sample of your system — `.kaif/hooks/settings-fragment.json` for Claude Code, `sample-*.json` for the others.
2. Merge its `hooks` object into that system's config — for Claude Code `.claude/settings.json` (shared with the team, committed)
   or `.claude/settings.local.json` (personal).
3. Reload the session if a hook stays silent (observed in Claude Code, VS Code, 2026-11-06: an edit of `.claude/settings.json` took effect
   within the running session, a few tool calls later — whether every client and version does so is not verified), then smoke the scripts by hand
   from the project root, with no `.kaif/refresh-marker.json` present. Use the block of YOUR
   shell — a redirect or a `printf` that one shell understands is a parse error in another. The lines carry no backslash: an agent's
   tool layer strips one escaping level, and `resume\nplan` reached the hook as `resumenplan` — no order (origin #151).

   POSIX shells (bash, zsh, sh — Git Bash on Windows too):

   ```sh
   node .kaif/hooks/prompt-refresh-timer.mjs < /dev/null
   printf '{"prompt":"resume plan the day"}' | node .kaif/hooks/prompt-resume-word.mjs
   printf '{"prompt":"plan the day"}' | node .kaif/hooks/prompt-resume-word.mjs
   ```

   Windows PowerShell (5.1 and later):

   ```powershell
   '' | node .kaif/hooks/prompt-refresh-timer.mjs
   '{"prompt":"resume plan the day"}' | node .kaif/hooks/prompt-resume-word.mjs
   '{"prompt":"plan the day"}' | node .kaif/hooks/prompt-resume-word.mjs
   ```

   In either block the first line must print a JSON order (stamp a fresh marker and it must print
   nothing), the second must print the order to run `/resume`, the third must print nothing. The
   empty stdin on the first line matters: the hook reads its event JSON from stdin, so a hand-run
   without it waits on the terminal forever (field: a two-minute timeout on the first try). If
   the second line stays silent, the event did not parse — check that the JSON reached the script
   intact (the byte-order mark PowerShell puts in front of a piped string is dropped by the
   scripts themselves).

To disable: remove the entries from your settings file. The markdown ritual keeps working
either way.

## Other agent systems

**The scripts are one implementation; only the wiring is per-system.** Each system names its own
config file, its own event names, and its own envelope for injected context — so the scripts take
`--emit <shape>` and the SAMPLE names the shape explicitly. Nothing is auto-detected: a hook must
exit silently on anything unclear, so a wrong guess would fail invisibly, while a wrong flag in a
sample is visible to a human reading it.

Contracts below were read in each vendor's live documentation on **2026-08-07**. Treat any row
older than a few weeks as a hypothesis and re-read the vendor doc before relying on it — hook
APIs were still moving through beta across the industry when this table was written. The end-of-turn cells of Codex, Copilot and Grok
Build were re-read on **2026-09-29** from the vendors' own GitHub repositories, pinned by commit (their documentation sites were not
reachable from that session). The Codex registrations were updated for KAIF 2.10.

| System | Sample | Canon after compaction | Hourly timer | STATUS guard |
|---|---|---|---|---|
| **Claude Code** | `settings-fragment.json` | ✅ | ✅ | ✅ |
| **OpenAI Codex** | `sample-codex-hooks.json` | ✅ SessionStart | ✅ UserPromptSubmit | ✅ Stop, project registrations from install/update |
| **Kimi Code** | `kimi-config-fragment.toml` — full KAIF set | ✅ pending mark → next `UserPromptSubmit` | ✅ plain stdout | ✅ exit 2 on `Stop`, once per session |
| **Cursor** | `sample-cursor-hooks.json` | ✅ `additional_context` | ❌ `beforeSubmitPrompt` cannot inject agent context | ❌ `stop` auto-submits a followup prompt instead |
| **Google Antigravity** | `sample-antigravity-hooks.json` | ❌ no session/compaction event exists | ✅ `PreInvocation` → `injectSteps` | ❌ field names match, blocking value not verified |
| **GitHub Copilot** | `sample-copilot-hooks.json` | ✅ `additionalContext` on `sessionStart` | ❌ injection not permitted on `userPromptSubmitted` | ❌ not wired — `agentStop` returns `{"decision":"block","reason"}`, 8 in a row (2026-09-29) |
| **Grok Build** | *(none needed)* | ⚠️ reads `.claude/settings.json`; **injection not verified** | ⚠️ same path, same gap | ⚠️ same path; `Stop` can block (8 per turn), its last-message field is `lastAssistantMessage` and no transcript path (2026-09-29) |
| **Meta Muse Code** | *(none yet)* | ❌ `PreCompact`/`PostCompact` exist, context-injection output not documented | ❌ prompt/LLM-call events exist, same injection gap | ❌ output contract of `Stop` not documented |
| **Windsurf / Cascade** | *(not supported)* | ❌ | ❌ | ❌ hooks cannot inject context at all — exit codes only |
| **Cline** | *(not supported)* | ❌ | ❌ | ❌ hooks are SDK plugins (TS/JS objects), not config-invoked commands |
| **Zoo Code** | *(markdown ritual)* | — | — | — no hook mechanism |

**The resume-word hook** reads `prompt` on UserPromptSubmit in Claude Code and Codex. A prompt such as
`resume — cancel` emits no resume order. On the first nonblank line below the command, put
`cancel resume` (or its Russian equivalent) to cancel the ritual. Task instructions such as
`Do not run tests` keep the entry order in effect. The Cursor,
Copilot and Antigravity samples omit it (prompt field not verified for those three clients).

**The clock hook — `clock-now.mjs` (2.10, epic PT).** In Codex it supplies the time on prompt and asks
for an explicit timestamp on a patch that introduces a placeholder. In Claude Code a moment written
from memory drifts with the amount of work done. The agent writes a PLACEHOLDER where a moment goes — the word `NOW`, `NOW-ISO`,
`DATE` or `TIME` between white square brackets (U+27E6 and U+27E7) — and the hook fills it in the tool input before the write runs:
`NOW` → `2026-10-23 14:41 +03:00`, `NOW-ISO` → `2026-10-23T14:41:10+03:00`, `DATE` → `2026-10-23`, `TIME` → `14:41`, the machine's
local time. Only `content` (Write), `new_string` (Edit) and `edits[].new_string` (MultiEdit) are filled — `old_string` must match
the file and is never touched; a backslash before the opening bracket keeps a placeholder literal (a text ABOUT them), and so does an
inline code span or a fenced block of a markdown file (origin #197). A word the write only carries stays literal: it already stands in
`old_string`, or in the file a Write replaces. A markdown write that brings the ASCII form `[NOW]` (or `[NOW-ISO]`) outside code gets
one line to the agent with the tool result (`PreToolUse` `additionalContext`) — the letters stay, the agent rewrites them; the prompt
line prints the exact characters. The limit is by WORD, not by
occurrence — a second `NOW` added next to a carried `NOW` stays literal too; write another word there (`NOW-ISO`, `DATE`) or take a
`date` probe. The answer
carries `updatedInput` and no `permissionDecision`: "allow" would skip the owner's permission prompt. Without the hook the canon
rule stands as written: take the moment with a `date` probe in the same call. The other systems' samples do not wire it — their
input-rewrite contract was not read.

**The subagent hook — `subagent-preamble.mjs` (2.10, epic PT).** Codex receives the canon through SubagentStart. In Claude Code a subagent starts with an empty
context and only the brief the main agent wrote; a brief that forgets the canon sends it to work blind. The hook puts a marked
preamble in front of the task of every `Agent` launch (`Task` before Claude Code 2.1.63): read IN FULL the documents of step 1 of
`/resume` — the list is read from `.kaif/skills-canonical/resume/SKILL.md` by the step's number, so a skill in the owner's language works the
same, and only files that exist are named — quote one canon line bearing on the task first in the report, and keep three bounds a
brief may lack: no subagents of its own, no commit, no push. The rest of the brief stays the main agent's job (AGENT_GUIDE.md →
"Brief to a subagent — five parts"). The answer carries `updatedInput` and no `permissionDecision`; a field deployment observed the
rewritten task reach 48 of 48 subagents without one. Each firing appends one JSON line to `.kaif/subagent-preamble.jsonl` (ignored —
session state). Without the hook the brief rule stands as written.

**The farewell hook — `stop-farewell-capture.mjs` (2.10, epic PT, origin #181).** Codex closing skills mark the current thread with `--handoff`. The closing rituals end
with a farewell written after the closing commit — the densest handover there is — and the owner used to copy it by hand into the next
chat. On the stop of a turn that ran a closing ritual the hook replaces `FAREWELL_MESSAGE_FROM_THE_PREVIOUS_CHAT.md` at the project root
with that turn's last message; `/resume` reads it first on the chat's first entry. Every stop of the closing turn writes and the last one
wins, except a stop that only answers another Stop hook's block or a neighbour session's message with no tool call after it. A background
task's notification does not open a new turn: a closing turn that waited on a polygon and wrote its farewell after the notification
replaces the interim line. `stop_hook_active` is not the test — it is already true on the first stop after the closure when a guard
blocked earlier in the turn. `.kaif/farewell-capture.json` records which closure wrote last. Both files are session state (ignored). Without the hook the owner's paste under `resume` stands as before.

**The context-window hook — `context-window.mjs` (2.10, epic PT, origin #188).** Codex uses the five levels above. Claude Code uses the following defaults. A field agent read a
warning at 70 % that already spoke of closing as the closure itself and stopped taking work with 30 % of the window left; another field
owner set his own line. The KAIF owner set the steps (2.10, decision №161): at 75 % a warning that the end of the window is near, at
80 % bring the work in hand to a logical cut, at 85 % start the soft closure, at 92 % finish the soft closure quickly — or start the forced
one. The hook says each step once (a step jumped over is not said: one line, the highest step reached); the warning carries no closing word.
The steps are `contextWindow.warnPct` · `cutPct` · `closePct` · `forcePct`; a project that sets only `closePct` gets the others at the
owner's spacing around it (−10 · −5 · +7), and a derived step that does not climb above the one before it is dropped. No hook event carries the window size, so the hook applies the vendor's rule
(1M for the models that run with it by default and for a `[1m]` model, 200K otherwise, `CLAUDE_CODE_DISABLE_1M_CONTEXT=1` holds 200K)
unless the project states `contextWindow.tokens` — the project's number wins over everything; without it a usage above 200K means the 1M
window. A field session saw a 1M window auto-compact at ≈ 89 % (887 621 tokens), so 85 % comes first there and the 92 % step may never
come; the point of a 200K window is not measured — a project whose sessions compact earlier sets lower steps. After a compaction the steps re-arm. Claude Code fires both this hook and the knowledge hook on a subagent's tool calls too, under the parent's session: a
subagent's event carries `agent_id` (observed), and both hooks stay silent on it.
Kimi Code reports its displayed context size as `token_counting.measured` in `agents/main/wire.jsonl` during a turn, before `Stop`.
The Kimi adapter therefore measures on `UserPromptSubmit` and `PostToolUse`, keeps `Stop.usage` as a fallback, and rejects records older
than the latest `context.apply_compaction`; `PostCompact` rearms the steps. Automatic compaction uses `loop_control.reserved_context_size`,
so its internal trigger need not equal the displayed percentage (Kimi Code configuration docs, `loop_control` and `token_counting`).

In Claude Code, set `contextWindow.claudePolicy` to `"project"` in `.kaif/kaif.json` when a project hook owns the closure policy. The shipped monitor keeps its measurements and liveness records, leaving decisions to the project hook. Its command also accepts `--observe-only` for installations that configure the registration directly. The first measured 75% in a Claude session silences the hourly refresh timer for that session. Explicit refresh commands and the timer in a new session remain available.

**The knowledge hook — `knowledge-moment.mjs` (2.10, epic MM, origin #160 · #159 · #186).** Codex registers it for prompts and tool results. A session
understood how a part works, or saw a map say otherwise, and the finding stayed in the chat. The hook speaks at the moments a memory is
written — the owner's word, an error of prediction (a failed call), a recalled document that may now be wrong, the first touch of a
component with notes — and on the SUM of plain work (twelve results), never on a timer: a field prototype's single ten-minute window
swallowed every novelty moment it was built for. It never blocks and never stops a turn (the field owner: «not a Stop hook!»). It sees
events, not understanding: the canon carries the rest — the `KNOWLEDGE:` line of the closing and loop rituals. A queued message — a
subagent's hand-back — reaches it as a prompt and is recognised as not the owner's; whether the owner's own mid-turn word reaches it is not yet observed. Without the hook the `KNOWLEDGE:` line stands as written.

**The testing hook — `test-after-code.mjs` (2.10, epic HC, origin #175 · #176).** Codex records source files touched through apply_patch. In 2.11 (#224), a tool result carries the testing order as developer context once per thread and turn while there is outstanding debt. Stop keeps the debt and returns silently in Codex. The next active turn can receive its own reminder when a tool returns. Two field
deployments of one owner built it the same week: a session wrote code, checked its syntax and said "done", or asked the owner whether
to test it. Every write of a file that changes the product becomes a test debt; only a RUN of its own kind clears it — a build, a
linter, `--check`, `--help` never do, and the body of a heredoc is data. Claude Code refuses Stop once per debt signature, and Kimi handles that continuation through its dispatcher. Without project data one kind `code`
(source files, configs excluded) is cleared by a command that runs the file itself — an interpreter with the file as its script; its
name elsewhere in a command (`git add`, `cat`, a commit tool) is not a run; a project names its kinds, runs, hygiene and deploys in
`.kaif/kaif.json` → `testHook` (the shape is in the script's header). When no run is possible or the owner forbade it —
`node .kaif/hooks/test-after-code.mjs --waive "<why>"`: the reason is
kept for the judge. A subagent's events are not judged (`agent_id`). State — `.kaif/test-debt.json`.

At the framework origin, `node framework/hooks/test-after-code.mjs --run-installed <source> <deployed-copy> [args...]` runs a known installed counterpart from its own project root. It forwards standard input and output, checks byte identity before and after the run, and records the matching source debt only after a successful run. Use this entry for a client whose tool result carries raw stdout.

Reading the table: a ❌ is a statement about that system's published contract, not about the
module. Where a system carries one hook out of three, wire that one — a partial mechanical
contour plus the markdown ritual is strictly better than the ritual alone, and the ritual is
complete by itself in every row.

**Grok Build needs no sample of its own:** its docs state that `.claude/settings.json` and
`.cursor/hooks.json` are read alongside its native `.grok/hooks/*.json`. Use the Claude Code
fragment as-is. One caveat worth knowing: in Grok's NATIVE contract the session/prompt/compaction
events are passive ("stdout is ignored"), so whether it honours `additionalContext` on the
Claude-compatible path is unverified — if the order never appears in your session, that is the
first thing to test.

**Meta Muse Code** (beta since 2026-08-05) published its hook contract at
`dev.meta.ai/docs/muse-code/extending.md` (re-read live 2026-08-21): twelve lifecycle events
including `SessionStart`, `PreCompact`/`PostCompact` and `UserPromptSubmit`; project hooks live in
`<project-root>/.muse/hooks.json`, and project/user hooks must be explicitly trusted
(`muse hooks trust <key>`) before they run. Still no sample here, but the reason has changed:
the contract is now published, yet it documents no output field that injects context into the
agent — and injection is what the hooks of this module do. The moment the vendor documents
an injection shape, Muse Code becomes a sample candidate; until then the markdown ritual is the
honest answer.

**Adding a system yourself:** read its live hook docs, find (1) the event that fires after context
is lost or per turn, and (2) the exact output field that injects context into the AGENT — not a
message to the human. If (2) does not exist, the system cannot carry this module, and the markdown
ritual is the honest answer, not a lesser one. If it does, add a shape to the `ENVELOPES` table in
the relevant script and a sample next to these.

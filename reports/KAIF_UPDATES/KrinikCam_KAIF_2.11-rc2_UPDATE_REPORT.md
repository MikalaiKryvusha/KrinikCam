# KrinikCam · KAIF 2.9 → 2.11-rc2 field update

**Delivered upstream:** NOT YET — local report requested

## Chronology

- The working tree began clean at `edc56ce`. The deployment marker recorded KAIF 2.9, Russian, origin tracking and five agents.
- Previewed and rehearsed the update in a temporary Git checkout. Applied the same pinned `F:/Temp/KAIF-2.11-RC2-2026-12-10/dist` in the project with the rehearsal receipt. The previous installation was 2.9, so the RC1 baseline did not apply. Both runs located the old 2.9 templates for the three-way comparison.
- The mechanical receipt records 16 replacements, 67 additions, 40 kept files and no in-place module merges. The core was also swapped. The installed core and RC2 manifest agree on SHA-256 `95995274321abf3926ad1ec83fef1590c3da7a11a1dec73802f5a391e9665ea9`.
- `sync` migrated the skill source to `.kaif/skills-canonical/`, added 24 skill comparisons to the update task and wrote 256 client copies. The three frozen Russian guides were reviewed for compatible changes. The device harness, release and signing rules, main-only workflow, build tooling, creed and prayer remained in place.
- Claude wiring added 12 registrations to the four existing ones. Codex wiring recorded 18 registrations. The project had no Codex model defaults, so `sync` supplied Sol, high reasoning effort and one concurrent thread.

## Field findings

- Migration required a second pass with the delivered core. The first `check` returned `INCOMPLETE: 15 artifacts missing` and the old task described the former skill paths as removals. Running `sync` from the installed RC2 migrated the local skill texts, produced the review and made the manifest check pass. Repro is a 2.9 deployment updated with its own core, followed by `check` and `sync`.
- The first `update-verify` returned exit 1 with `update-verify REFUSED: unresolved local KAIF rules`. Its three references pointed to [interview 026](../../interviews/interview_026_kaif_rc2_rules.md). The owner supplied three decisions in chat. The applied decisions are recorded in the interview.
- Once the choices were applied, the verifier required the incoming `## 🔁 The cycle` section in the local night-loop skill. Added that section with the shared cycle rules and retained the local verification procedure. The next run exited 0. Its advisory comparison printed 1,311 unmatched upstream lines and 19 locally edited lines, because the legacy skill comparisons include complete English templates against local skill bodies. The post-merge module audit recorded zero absent template modules.
- The refreshed owner queue surfaced an older completed-name interview, `interview_004_DONE_source_timeout_and_usb_permission.md`, as stale because its header still describes work in progress. Existing interviews were preserved. Current decision requests live in interview 026.
- The closing forecast recorded document-budget warnings for `STATUS.md`, `MASTER_PLAN.md` and `AGENT_GUIDE.md`. Some upstream skills are distributed in English under the Russian deployment.

## Release-note checks

The project's registered Claude Code and Codex `UserPromptSubmit` commands were executed with mock client event envelopes. Each command passed seven scenarios. For the requested cases:

| Prompt | Installed hook | 2.9 backup |
|---|---|---|
| `resume — cancel` | Silent | Entry order |
| `resume` then `cancel resume` | Silent | Entry order |
| `resume` then `Do not run tests` | Entry order | Entry order |

- The additional cases covered Russian inline cancellation, CRLF with a blank line before the cancellation, bare `resume` and ordinary prose. Active orders pointed to the root refresh witness from an event with a nested working directory.
- `check` returned `manifest satisfied: 123 files + 204 agent artifacts present`. Hook wiring was idempotent and `git diff --check` passed. The installed test-debt hook self-test passed, including clearing only the matching old generic debt with a configured harness. The closure forecast passed the experience and attribution checks.
- RC2 can lift ordinary quiet hours after a recent owner prompt. This deployment's existing silent window is 23:00–09:00. Added the matching `contour.noCalls` window to preserve that behavior. A direct probe checked suppression at 01:00 after a recent prompt, the upstream default behavior without the added entry and the 09:00 boundary.
- Checked the files for Codex test reminders and the new skill mirrors, including Russian writing and project consolidation. A fresh client trust session, a live Codex test-debt carryover with the actual KrinikCam harness, a clean installation, external watchdog recovery after a real outage, audio playback and Android device testing were outside the observed run.
- A Git fixture with a temporary local remote verified that explicit staging handles a file with spaces and a staged rename, prints the index diff, increments the build and leaves an unstaged draft outside the commit. Unrelated staged paths and directory inputs were rejected before the version bump. Release preflight refused an unstaged draft and an existing release artifact. A failing Windows wrapper restored the version. A simulated release with a fixture APK and a stub GitHub CLI tagged a commit containing only `version.json` and removed its temporary artifact.

## Rules reviewed with the owner

| Local rule | RC2 rule | Owner decision and consequence |
|---|---|---|
| `dayloop` and `nightloop` exited on a direct request | Handle the request and resume autonomous work | Adopt resumption. After building an APK on request, the agent picks up the loop automatically. |
| Day and night can take eligible work from the general backlog | All modes consume an approved queue and can close when it is empty | Keep the local scope. An empty dedicated pool does not stop these runs while the general backlog has eligible work. |
| The project helper bumped the build and staged the whole tree | Closing permits a project helper, and the default manual steps name files and inspect the index | Use named staging for closing and release. Keep the build bump and leave drafts outside the index. |

Compatible release rules and the owner's selected rules are applied. The RC2 verifier enforces owner review even when the outgoing core wrote the task.

## Final state of this pass

- Actual version `2.11-rc2`. The receipt records `verifiedAt: 2026-12-10T15:21:39+03:00`. The verifier cleaned the installer and task. The first budget gate on RC2 recorded the existing document-budget debt and passed. The update and field report were kept local.
- Historical version references in the previous update report, running history and tool annotations describe their original releases. Both README badges record the installed release.
- Experience recalled. EXP-0027 says to cross-check adopted lifecycle skills against the current release. EXP-0036 says to inspect frozen translations and actual module changes even with green machinery.
- Next release request. Distinguish moved skills in the legacy task before printing a removals list. Offer the neutral migration review before the first post-update manifest check.

> VERIFIED WITH CAVEATS — Independently confirmed the pinned KAIF 2.11-rc2 deployment, both registered resume commands, the three recorded owner choices, literal named-path preflight, and release rejection and version rollback. Live client hook trust, an autonomous cycle, and an Android APK build or publication were not exercised in this pass.

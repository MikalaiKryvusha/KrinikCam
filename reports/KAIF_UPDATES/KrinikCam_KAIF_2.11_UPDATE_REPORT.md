# KrinikCam upgrade from KAIF 2.11-rc2 to 2.11
**Delivered upstream:** NOT YET

## Field findings

- **S2 · [#235](https://github.com/MikalaiKryvusha/KAIF/issues/235).** The reissue still contains `else if (existsSync(loop)) msg ||= loopContinuation;`. Codex can surface a blocking Stop reason as a user message. KrinikCam suppresses this restart by default. Keep working in the same turn or use a watchdog for recovery. Only an explicit `KAIF_VISIBLE_LOOP_RESTART=1` in the Codex environment restores the visible restart. The logical cut still starts handover when no restart will occur. Reproduce in a disposable session by arming the loop, sending Stop with a low usage sample, then repeating at the cut.
- **Local configuration.** The incoming generator sets `default_subagent_model: 'gpt-6.2-sol'`. Replacing the core loses a local edit to the defaults. Restored the machine policy in the generator and checked both TOML files. Main and child defaults are now `gpt-6.3-astra` with high reasoning. Check again after the next core replacement.

## Chronology and scope

On 2026-12-16 the six release asset SHA-256 digests matched GitHub's [v2.11 release](https://github.com/MikalaiKryvusha/KAIF/releases/tag/v2.11). Used the committed distribution from `191e39d`, excluding unpublished changes in the adjacent KAIF checkout. Rehearsed against a snapshot, then supplied the rehearsal receipt to the live update. Build `e2c286748a1f`.

The live receipt records 24 replacements, one merged module, zero additions and 96 kept files. Compared the RC2 and release framework sources. Retained localized skills, project identity, creed and owner documents. Kept historical RC2 references and updated current version labels. Adopted the revised contour caller identification. The skill sync wrote 256 copies with zero failures. Hook wiring found all 16 Claude registrations and confirmed Codex wiring.

## Verification

- [TESTED: `node .kaif/kaif-core.mjs check`] — 123 files and 204 agent artifacts present. Closing gates passed with inherited document budget warnings. No changes to application modules or owner knowledge directories relative to the pre-update snapshot.
- [TESTED: `node .kaif/hooks/test-after-code.mjs --selftest`] — all cases passed, including outdated and identical installed copies ([#231](https://github.com/MikalaiKryvusha/KAIF/issues/231)).
- [TESTED: upstream `tools/sandbox/probes/codex-window.mjs .kaif/hooks` with visible restart explicitly enabled] — passed, including logical cut and a fresh owner instruction during handover ([#233](https://github.com/MikalaiKryvusha/KAIF/issues/233), [#234](https://github.com/MikalaiKryvusha/KAIF/issues/234)).
- [TESTED: isolated default-mode event replay] — armed and disarmed Stop returned an empty object at 50% usage, explicit stop halted the loop and the 84% sample initiated handover.
- [TESTED: `node .kaif/hooks/stop-farewell-capture.mjs --selftest` and two Stop events] — a marked farewell survived a one-line answer to Stop feedback. [#236](https://github.com/MikalaiKryvusha/KAIF/issues/236) describes a different local hook. No replacement was required here.
- [NOT-TESTED] Fresh desktop client rendering, physical Android devices, voice playback and live unattended runs. No tickets or reports published.

## Requests for upstream

Support a quiet continuation mechanism with system provenance. Preserve configured agent defaults through core replacement.

## Independent verdict

> VERIFIED WITH CAVEATS
>
> Both release SHA-256 hashes match. Build `e2c286748a1f` and 123 files plus 204 agent artifacts checked. Of 21 locally customized paths, 19 were unchanged, the guide changed version only, and autoloop gained the #235 explanation. Core and Codex agree on Astra/high. In-memory Stop replay confirmed silent default at 50%, explicit restart opt-in and handover at 80% and 85% by default. For #236 I reviewed the passing farewell self-test log without independently replaying the live Codex UI. No blocking finding.

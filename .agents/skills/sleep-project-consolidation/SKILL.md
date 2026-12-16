---
name: sleep-project-consolidation
description: >-
  Reconstruct recent work, find obsolete or duplicated material, and propose lasting knowledge in one report. Use for project consolidation, project sleep, «сон проекта» or «собери знания проекта». Trigger aliases (ru): «сон проекта», «собери знания проекта», «разбери накопленные решения проекта»
---

# /sleep-project-consolidation

Use the repository and its maintained records to establish the state of the project. Preserve the most useful knowledge for later sessions. Produce a single report.

## Analyse the project

**Keep this stage read-only.** Identify the project root and scope. Inspect Git status, active and staged changes, recent history and relevant project notes. Preserve uncommitted changes and sensitive data. Use existing evidence and static inspection. Running unfamiliar tooling, contacting external services or changing the tree requires authorization for that action.

1. **Reconstruct.** Record completed work, active changes, unresolved decisions and risks. Confirm claims from the current source, tests, configuration and maintainers' decisions. Record discrepancies between observed behavior and approved requirements.
2. **Reduce clutter.** Investigate duplication, conflicting guidance and obsolete material. Check dynamic and external references before proposing removal. Mark each candidate safe, requiring validation, or retained. State the reason and any validation needed.
3. **Consolidate knowledge.** Consider invariants, decisions, operational procedures, lessons and open questions. Admit a durable entry when evidence supports it and a future session would benefit from finding it. Prefer one existing source of truth. Give the target file or section, evidence and proposed text or diff. Preserve consequential history.
4. **Develop hypotheses.** Use observed connections between components to propose a small number of useful improvements. Give the anticipated effect, risk and smallest check that could resolve each hypothesis. Omit hypotheses the evidence cannot support.

Attach a path, line, commit, test or other record to each material finding. Label evidence as **VERIFIED**, **CORROBORATED**, **INFERRED**, **HYPOTHESIS** or **UNKNOWN**. Put open questions beside their validation path.

## Deliver one report

- **State.** What the project actually contains, what changed, and what remains uncertain.
- **Proposals.** Prioritized cleanup, knowledge updates and hypotheses. Each proposed edit has its target, evidence, and effect.
- **Approval.** List the edits the owner can approve individually. Analysis ends at this point.

## Apply approved items

Check the current worktree again. Apply only the specifically approved items and preserve unrelated work. Verify the resulting diff, links and affected behavior. Update the same report with the result and any items still open. Follow the project's authorization for commits and external actions.

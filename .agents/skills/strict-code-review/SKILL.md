---
name: strict-code-review
description: >-
  Enable strict recurring independent code review for the current chat when the owner explicitly asks for strict code review, a fresh judge for every code change or commit, or the KUMM review procedure for this session. A one-off diff review, an example trigger, and questions about the mode leave the current mode unchanged. Trigger aliases (ru): «в текущем чате работаем со строгим ревью кода», «включи строгое ревью кода до конца чата», «в этой сессии каждый коммит кода отдавай независимому судье», «работаем по KUMM — после каждого куска кода — свежий ревьюер и повтор до чистого раунда»
---

# Strict code review for this chat

On activation, tell the owner immediately in their language which words triggered the skill and what they mean. For example, “Trigger recognized. I understood your request as starting strict periodic code review for the current work in this chat. Each finished code change gets an independent review, with another round after fixes.” If the request includes coding work, continue it in the same turn.

Apply the mode to the current work and subsequent coding in this thread. Carry it in a same-thread context summary. A new chat starts with ordinary KAIF judging at completion of a substantial work item. When the owner asks to return to ordinary review, acknowledge the change and resume that cadence. A single request to review a diff applies to that diff alone.

1. At each finished piece of code and before committing code, give a **fresh independent reviewer** the acceptance criteria, the exact diff and the affected files, including new files. Use the same clean verdict for the commit when the reviewed change is identical. Respect the project's concurrent-agent budget. Omit the author's rationale, earlier verdicts and suspected findings from the brief. Ask for the file and line, a failure scenario and an observable check for each finding.
   Review the change in the context of the whole project. Follow the project maps into the actual entry points, callers, data and state lifecycles, and affected workflows. Judge whether the change solves the task effectively, fits the project's existing contracts and preserves the behavior those workflows rely on. Use a representative end-to-end path to support the verdict and tie findings to the new diff.
2. Verify each finding yourself against the code or a focused run. Fix confirmed defects and rerun their checks. Record why a refuted finding fails reproduction. Assess correctness first, then simplifications and missing checks.
3. Give the revised diff to a fresh reviewer. Finish when a round yields zero confirmed defects. Cosmetic suggestions can be declined with a reason. If the same defect survives three fix rounds, enter the project's bug-research procedure. If no independent reviewer is available, report the outstanding review and keep the verdict pending.
4. When a commit is part of the task, record the result in its message: `review: <R> rounds — <N> findings, fixed <K>, refuted <M>`. For a typo or comment-only edit record `review: skipped — <reason>`. If a verdict arrives after an already published commit, attach it using the project's authorized review-record procedure. Review mode alone grants no permission to commit, push or publish.

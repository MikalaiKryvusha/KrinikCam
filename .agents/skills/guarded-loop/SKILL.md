---
name: guarded-loop
description: >-
  Compatibility entry for autonomous work with external recovery. Select the owner's deadline, or one hour and a ten-minute check by default. Trigger aliases (ru): «защищённый цикл», «работай в защищённом цикле», «цикл с будильниками», «работай автономно с будильниками»
---

# /guarded-loop — compatibility entry for /autoloop

Load `.kaif/skills-canonical/autoloop/SKILL.md` and its watchdog reference. Pass the original duration, the external check interval and the request to arm recovery.

KrinikCam's local guard is `node tools/watchdog.mjs arm --deadline "HH:MM"`. Run it as a
background task and keep the original deadline in the handover. Use `node tools/watchdog.mjs status`
to inspect its state and `node tools/watchdog.mjs stop` to disarm it. The shared watchdog reference
defines the heartbeat and restart limits.

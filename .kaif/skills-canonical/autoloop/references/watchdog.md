# External recovery for an autonomous run

The watchdog checks progress from outside the agent. Prefer the harness's supported scheduler and the project's documented local recovery command. Confirm the watchdog can run independently. Use a single-instance lock and choose the stale-pulse tolerance from measured work durations. The default interval for `/guarded-loop` is ten minutes.

For a timed run write `armed until <ISO>` in the first pulse and record the time in `.kaif/guarded-loop.json`. For a queue run record the queue condition. If the external harness requires a duration, use recovery only up to the horizon the owner authorized. Record the chosen condition and interval where a fresh session can read them.

After each completed step append `<ISO> | <item> | <status> | next: <action>` to `.kaif/heartbeat.log`. A timer cannot stand in for proof of work. The last pulse and STATUS are the restart information.

On a stale pulse, verify the owner has not stopped the run. Use the existing recovery entry and preserve the original deadline. Wait through the configured cooldown before another restart. After about three consecutive recoveries without forward progress, disarm, record the blocker and report it. A normal completion writes the final pulse and disarms the external watchdog. A context handover during an active run preserves the watchdog and its original bounds.

---
name: AFI APM Demo UC3 (dbpool)
status: paused
summary: Local Docker demo for AFI Use Case 3 that triggers a HikariCP connection pool overload and shows AppDynamics detecting and propagating it.
next: Design a separate memory-leak scenario (which service leaks, how it is triggered, which AppD signal detects it) as a new scenario next to the pool overload.
blocked_by:
updated: 2026-12-02
---
<!--
Maintained by Claude Code, read by cc-projects.
status: idea | active | paused | blocked | done | abandoned
Git state is computed by cc-projects. Don't write it here.
-->

# AFI APM Demo UC3 (dbpool)

## Current state
Phases 1 to 3 are built and on main: 5 Spring Boot services (frontend, checkout, orders, inventory, reporting) plus PostgreSQL, with Prometheus/Grafana for the agent-free view.
AppDynamics Java, DB (official image v26.7.0) and Machine agents (on the host) are wired in and switchable via `AGENT_ENABLED`; `stack.sh` starts and stops everything.
Load tooling: normal/overload k6 scripts, bash fallback, combined `scenario.*`, and `baseline-24h.sh` for Anomaly Detection training.
RUNBOOK.md (German) covers setup on a fresh VM, the overload, Phase 2 and Phase 3. The working tree has an uncommitted change setting orders `connection-timeout` to 3s.

## Next steps
- [ ] Add a memory-leak anomaly as a separate scenario (own trigger endpoint/flag and load script), leaving the pool-overload demo untouched
- [ ] Settle the orders connection-timeout (3s vs 10s) and keep RUNBOOK.md consistent with it
- [ ] Full dress rehearsal on the presentation machine: start, pre-warm the baseline, confirm no swapping, run the overload (guess)
- [ ] Confirm in the controller that the Health Rule, Policy and Action fire and that `reporting` stays green during overload (guess)
- [ ] Delete or re-sync branch `phase3-5-service-topology` now that main contains it (guess)

## Open questions
- Memory leak: which service carries it, and is it on main or its own branch like Phase 3 was? Heap is capped (-Xmx256m), so leak rate must be tuned to stay visible without OOM-killing mid-demo.
- 3s or 10s connection-timeout for the live demo? 3s surfaces errors faster but caused a startup health-check blip; it was reverted once on 2026-09-14.
- RUNBOOK.md still says "Phase 3 (Branch ...)" and tells a fresh VM to check out the phase3 branch, although main already contains Phase 3. Update?

## Decisions
- 2026-12-02: project paused; next extension is a memory-leak anomaly in a separate scenario, because the user wants a second anomaly type without touching the working pool-overload demo
- 2026-10-16: baseline-24h.sh checks liveness and pauses during outages, because outage traffic was polluting the Anomaly Detection baseline
- 2026-09-27: added stack.sh as the single start/stop/status entry point, because the stack had too many moving parts to start by hand (guess)
- 2026-09-24: Phase 3 5-service topology (checkout + low-rate reporting control) merged into main, because it shows two-level propagation and live DB exoneration
- 2026-09-17: AppD access key no longer passed as a JVM -D flag, because it leaked into process listings (guess)
- 2026-09-10: orders connection-timeout shortened to 3s, because errors surfaced too slowly (reversed 2026-09-14: back to 10s; now under reconsideration in the working tree)
- 2026-09-10: Machine Agent runs on the host, Java agents forced to its host identity, because the containerized agent did not link tiers to the host (guess)
- 2026-09-10: use the official appdynamics/db-agent image v26.7.0, because it avoids maintaining a custom DB agent container (guess)
- 2026-09-08: Grafana/Prometheus moved off default ports, because they clashed with other local stacks
- 2026-09-04: Prometheus/Grafana dashboard added, because the overload needs to be visible before AppD is available

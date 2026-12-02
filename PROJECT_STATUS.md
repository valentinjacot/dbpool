---
name: AFI APM Demo UC3 (dbpool)
tagline: AppDynamics anomaly-detection demo environment
status: active
summary: Local Docker demo for AFI Use Case 3 with two independently triggerable anomalies (orders connection pool overload, inventory memory leak) that AppDynamics detects and propagates.
next: Add the AppD side of the memory leak to appd/healthrules.md and the controller: health rule on inventory heap utilization (warn 75%, crit 85%) plus GC time, and check that Automatic Leak Detection finds the snapshot map.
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
Phases 1 to 3 on main: 5 Spring Boot services (frontend, checkout, orders, inventory, reporting) plus PostgreSQL, Prometheus/Grafana, and AppD Java/DB/Machine agents switchable via `AGENT_ENABLED`; `stack.sh` runs it all. Orders connection-timeout is 3s.
Branch `memory-leak-scenario` adds scenario 2: a never-evicted snapshot cache in inventory, toggled at runtime (`/api/inventory/admin/leak/*`), driven by `loadtest/memleak.sh` / `memleak.js`. Verified end to end: `run` holds the heap at ~85% with no user impact, `crash` (uncapped) ends in a GC death spiral and checkout/frontend return 502 after ~7s (checkout now has 2s connect / 15s read timeouts), `recover` restarts inventory. Pool overload unchanged (46/60 failing); the scenarios do not affect each other.
Grafana dashboard `memory-leak.json` (8 panels: heap %, old-gen floor, GC, latency, 5xx propagation, scrape status, pool contrast, leak ground truth) is provisioned next to `pool-overload.json`. RUNBOOK.md section 10 (German) documents both.
In progress at wrap-up (2026-12-02): both scenarios back to back (pool overload, then leak `run`), after which inventory is recovered and `baseline-24h.sh` starts for Anomaly Detection training (until ~2026-12-03 17:00).

## Next steps
- [ ] AppD side of the leak: health rule on inventory heap utilization (warn ~75%, crit ~85%), GC time; check Automatic Leak Detection picks up the snapshot map; add to `appd/healthrules.md`
- [ ] Check `./loadtest/baseline-24h.sh status` for errors and confirm both scenarios showed up in the AppD controller
- [ ] Merge `memory-leak-scenario` into main once the AppD side is in place
- [ ] Update RUNBOOK.md: orders timeout log lines still say 10000ms (now 3000ms); section 9 still calls Phase 3 a branch
- [ ] Full dress rehearsal on the presentation machine: start, pre-warm the baseline, confirm no swapping, run both scenarios (guess)
- [ ] Delete branch `phase3-5-service-topology` now that main contains it (guess)

## Open questions
- Should `crash` be part of the live demo, or only `run` (early warning) with `crash` as a backup story? The cliff is abrupt (~30s from full heap to dead).

## Decisions
- 2026-12-02: run `memleak.sh recover` before starting the 24h baseline, because otherwise Anomaly Detection would learn the leaked ~85% heap as normal
- 2026-12-02: memory-leak Grafana dashboard leads with heap % (75/85 thresholds) and the old-gen floor, and includes pool-pending and scrape-status panels, because the story is early detection before user impact plus a differential diagnosis against the pool scenario
- 2026-12-02: checkout calls downstream services with 2s connect / 15s read timeouts (same auto-detected HTTP client, only timeouts added), because a hung inventory otherwise turned into a 20s+ hang instead of a visible 502; 15s stays above the ~8s worst case of orders under pool overload
- 2026-12-02: leak default cap 150 MB (not 180), because at 180 MB the live heap sits at ~96% of 256 MB, too close to the GC cliff while normal traffic runs
- 2026-12-02: two-stage leak arc (capped `run` = early warning without user impact, uncapped `crash` = impact + propagation), because the uncapped leak goes from healthy to dead in ~30s and the early-detection window is what the RFP scores
- 2026-12-02: memory leak lives in inventory as a runtime-toggled, off-by-default snapshot cache on its own branch, because inventory is on the checkout path (propagates up) but off the orders pool path, and reporting must stay the healthy control
- 2026-12-02: project resumed (was paused earlier the same day) to build the memory-leak scenario
- 2026-12-02: orders connection-timeout committed at 3s (reverses the 2026-09-14 revert), because the user chose to keep it
- 2026-10-16: baseline-24h.sh checks liveness and pauses during outages, because outage traffic was polluting the Anomaly Detection baseline
- 2026-09-27: added stack.sh as the single start/stop/status entry point, because the stack had too many moving parts to start by hand (guess)
- 2026-09-24: Phase 3 5-service topology (checkout + low-rate reporting control) merged into main, because it shows two-level propagation and live DB exoneration
- 2026-09-17: AppD access key no longer passed as a JVM -D flag, because it leaked into process listings (guess)
- 2026-09-10: orders connection-timeout shortened to 3s, because errors surfaced too slowly (reversed 2026-09-14: back to 10s; reinstated 2026-12-02)
- 2026-09-10: Machine Agent runs on the host, Java agents forced to its host identity, because the containerized agent did not link tiers to the host (guess)
- 2026-09-10: use the official appdynamics/db-agent image v26.7.0, because it avoids maintaining a custom DB agent container (guess)
- 2026-09-08: Grafana/Prometheus moved off default ports, because they clashed with other local stacks
- 2026-09-04: Prometheus/Grafana dashboard added, because the overload needs to be visible before AppD is available

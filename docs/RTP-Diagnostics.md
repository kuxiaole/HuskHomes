# RTP investigation, 2026-12-18

The 2026-12-17 Lophine 26.2-908-abae29c log reports a `structure_starts` failure at
chunk `(2585,3627)` at 14:23:28 and a HuskHomes refill timeout at 14:23:58.
There is no target coordinate in the old plugin log. A stalled server can also stall the
completion callback. The `CubicSpline` exception and its relationship to RTP remain unconfirmed.

## Tracing a destination

Set `rtp.diagnostics` to `true` in the destination server's `config.yml` and run
`/huskhomes reload`. It defaults to `false`. Revert the setting and reload when finished.
Reload replaces the built-in queue and discards cached points.

Filter for `[RTP]`. Group lines by server, process and `id`. `source` identifies `REFILL`,
`LOCAL` or `CROSS_SERVER`. `mode=recheck` consumes an existing candidate. A fallback search
gets a new ID. Requests contain no player names, player IDs or command arguments.

* `attempt` counts candidate checks within one search. `chunk=(x,z)` uses floor division by 16,
  including negative coordinates. `time_ms` is Unix time in milliseconds and `elapsed_ms` uses
  monotonic time since the search began.
* `stage=chunk-load` with `event=start` is emitted immediately before calling the server API.
  A check can end at the border without ever submitting a load. A load request can be satisfied by
  an already loaded chunk, disk or generation. The trace cannot distinguish these outcomes.
* `event=chunk-load-success` followed by `stage=region-wait` separates native completion from
  scheduling. `snapshot`, `terrain` and `protection` track subsequent checks.
* `event=timeout` ends the caller's wait. `event=late-chunk-load-success` means the native future
  returned afterwards. Late callbacks cannot supply a destination or restart a rejected search.
* Trace output is limited to 40 lines per second per plugin instance. `suppressed` reports dropped
  lines on the next emitted event. Warnings still identify the last known stage when tracing is off.
  Missing lines cannot rule out a request. Compare the target and its generation dependencies,
  the server's actual `rtp.region` and `rtp.world_regions`, and that world's saved spawn.

## Recovery

Each background search holds one shared slot and one world reservation until its underlying
work finishes. If the server never completes a native load, that slot stays unavailable.
After a failed or empty search the world skips 1, 2, 4, 8, 16 and then at most 32 eligible
refill passes. Success resets the delay. Immediate requests keep their own search deadlines.
Setting `rtp.queue.enabled` to `false` stops preparation after reload. It leaves local and
cross-server searches available and cannot retract generation already submitted to the server.

For a controlled comparison, start from identical isolated copies of the same pre-generation
save and server build, reproduce the same workload, and vary only `rtp.queue.enabled`. Compare
actual generation, load targets, dependency chunks and the first core failure across repeated runs.

## Pre-change review

| Finding | Path and context | Ownership, lifetime and impact | Folia rules |
| --- | --- | --- | --- |
| must_fix | Async timer → global refill → async normal search → safe ground → native load → region snapshot | The timed search released the server and world permits before the pending check finished. A controlled test with one permit saw two pending validations after the 30-second timeout. Keep permits until completion and discard late results. | 2, 8 |
| must_fix | Timer → `scheduleRefill` → scheduler vs. tick → ground completion → queue lock | The MockBukkit full suite produced a JVM-confirmed lock cycle between the engine and scheduler. Publish task handles under the queue lock, then schedule or cancel outside it. This does not establish that a production scheduler uses the same locking. | 1, 2, 8 |
| must_fix | Command, Redis, inbound continuation or refill → recheck or fresh search → Bukkit safe ground | Callers include async workers, entity threads and the Redis subscriber. World border belongs to the global region. Capture height bounds there and read chunks only in the target region. Carry detached positions and snapshots across callbacks. | 1, 6, 7 |
| must_fix | Timeout, world removal, reload or disable → queue/engine close → pending load or scheduled callback | Closing the outer future did not stop work already queued for a region. Invalidate old searches and skip downstream stages. The server controls generation already submitted. | 2, 6, 8 |
| must_fix | Timed RTP → entity countdown → `Teleport.execute` → transaction validation → cooldown database | Stop the repeating task on its owner and defer database work to an async task. Keep the warmup reservation until validation exits. | 6, 8 |
| must_fix | Command and tab suggestions → world list, local RTP completion → `BukkitUser.teleportLocally` → border check | Async or entity callers must not enumerate live Folia worlds or inspect live borders. Publish detached world metadata and dispatch the final RTP border check globally before the entity task. | 1, 4, 6, 7 |
| suggested_fix | Repeated refill failure → next timer pass | One warning could conceal repeated work. Pace failures per world, and correlate attempts with chunk submissions and completions. | 8 |
| uncertain | World generation → `CubicSpline` | Production radii, spawn, dependency chunks, server implementation and pre-generation saves are unavailable. Timing alone cannot establish causality. | 8 |
| defer | Existing event listeners outside RTP | The repository's Folia 26.3 build 5 review found no callable dispatch path for `BukkitEventListener.onPlayerTeleport(PlayerTeleportEvent)`, `BukkitEventListener.onPlayerRespawn(PlayerRespawnEvent)` or `PaperEventListener.onPlayerRespawn(PlayerRespawnEvent)`. Dispatch on the production 26.2 forks is unverified. | 5 |

## Verification

1. **Functionality.** Fresh, queued, Redis and post-join searches retain the existing routing,
   protection and payment semantics. Empty or rejected cached checks still fall back to a fresh
   search with a separate deadline. The background limit does not limit foreground traffic.
   No production settings were changed. The scan respects the world's exclusive ceiling and
   the configured maximum height, including space for the player's head.
2. **Threading.** Global tasks resolve worlds and borders. Folia command workers receive copies
   of world metadata refreshed every 20 ticks. The target region takes the snapshot after at
   least one tick. Workers scan the detached snapshot. The shared warmup timer now hands
   transaction revalidation off to an async task. No scheduler submission or cancellation
   occurs under the queue monitor. No blocking future waits were introduced.
3. **Lifecycle.** The original 30-second reproduction failed with two outstanding validations
   at a limit of one. The regression uses a shorter injected test deadline and holds at one.
   Tests also cover late completion, recovery, queued region cancellation, replacement worlds,
   reload, disable and task lock ordering. A server-owned native load can outlive its caller.

On 2026-12-18 the forced Gradle builds for Common, Bukkit and Paper passed with
`-PpaperOnly -Pplugin_version=4.11.2-rtpfix`, Paper API `26.2.build.135-stable` and the shaded
JAR audit enabled. All 430 tests passed (69 Common, 349 Bukkit, 12 Paper), with no skips.
The tests use controlled futures, MockBukkit and simulated transport. No live Folia, Lophine,
Shiroha, proxy or Redis run was performed. Fabric was excluded.

Artifact `target/HuskHomes-Paper-4.11.2-rtpfix-a6fce4b-indev.jar`

SHA-256 `72242CF1142867DE73674D5C80BB7AC8B38855DB807217640516A472289EC0B5`

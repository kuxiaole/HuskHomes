# Folia 26.3 Compatibility Notes

## Scope and Sources

- Fork baseline: `kuxiaole/HuskHomes`, `837c175735170b62b1f5ba052ddc09dea301391b`.
- Upstream inspected: `WiIIiam278/HuskHomes`, `a68a95124c0768d16421b6c5bd1c84bbd2972284` (2026-10-13).
- Target inspected: Folia 26.3 build 5, `8cffa9059ad6bbc2b28510c38ed61a51098d4971`.
- Target Paper source: `03af8b42915773171808f20fe01b763f847a0d7d`.
- Paper compilation dependency: `io.papermc.paper:paper-api:26.3.build.49-alpha`.
- Existing explicit cross-server RTP syntax and broker transport behavior are retained.
- Automatic Redis RTP server selection is independently controlled by `rtp.auto_cross_server` (default `false`).
- This is a source compatibility update and static threading review, not certification of all integrations.

## Selected Upstream Fixes

- `9ed80cc4` / #1036: use the command executor's world/server RTP permissions, including console commands.
- Shared hooks from `a68a9512` / #1039: tolerate a late LuckPerms provider and Plan extension service.
- Fabric-only dependency loading, Fabric 26.3 migration, CI changes, and removal of Fabric 26.1.2 were not imported.

## Threading Review

| Classification | Entry and call chain | Context and owner | Boundary values and cleanup | Rules |
| --- | --- | --- | --- | --- |
| must_fix | Commands / inbound teleports -> BukkitUser getters | Async callers; player-owned state | Entity scheduler publishes position, health, velocity, metadata, respawn and permission snapshots; replaced adapters stop updating; task registry cancels on disable | 2, 6, 8 |
| must_fix | RTP -> findSafeGroundLocation -> getChunkSnapshot | Async chunk completion; target chunk's region | Official async chunk API, then region scheduler, then an immutable ChunkSnapshot | 1, 3, 6, 7 |
| must_fix | Teleport -> teleportLocally -> platform teleportAsync | Player entity context | Paper directly calls the native async API; Folia never selects synchronous teleport | 1, 4, 6 |
| must_fix | Teleport callback -> invulnerability / plugin message | Async caller; player entity owner | Writes are scheduled at the player; disabled plugins reject new callbacks | 6, 8 |
| must_fix | Login / commands / broker callbacks -> shared caches | Multiple region and async threads | Concurrent player/saved-user tables, immutable network-list values, bounded concurrent list cache | 2, 8 |
| must_fix | Quit -> offline-position persistence | Entity callback -> async database work | Capture position before leaving the entity context; remove cached saved-user data | 6, 8 |
| must_fix | onDisable -> task cancellation | Global shutdown context | Track and cancel entity, async and global tasks before closing subsystems; completed tasks release references | 7, 8 |
| uncertain | Third-party economy, permission and custom-event listeners | Depends on the third-party implementation | No Folia 26.3 integration-server evidence is available | 6, 8 |

Folia detection runs during enable and is cached. Scheduling continues to use the existing MorePaperLib wrapper, whose Folia implementation calls official scheduler APIs. No reflective scheduling is added.

Off-owner player reads use snapshots. Movement state is refreshed once per entity tick; effective permission maps and the unloaded respawn location are refreshed once per second. Owner-context reads remain live. Permission checks still use the server's permission provider, preserving wildcard and default-permission semantics.

`getBedSpawnLocation()` remains inherited from `OfflinePlayer`; it was not removed from the effective Player API. Its validating default is inappropriate for cross-region respawn reads. The Paper implementation instead uses `getRespawnLocation(false)`, which does not load or validate another region's blocks.

## Native Event Limitations

The following existing listeners must not be assumed to run on Folia 26.3. The Folia teleport/respawn implementation does not provide their normal Bukkit event dispatch path:

- `BukkitEventListener.onPlayerTeleport(PlayerTeleportEvent)`: saving `/back` positions from other plugins' teleport events is unavailable through this event on Folia.
- `BukkitEventListener.onPlayerRespawn(PlayerRespawnEvent)` and `PaperEventListener.onPlayerRespawn(PlayerRespawnEvent)`: event-driven global respawning is unavailable through these listeners on Folia.

The listeners remain for non-Folia servers. No replacement mechanics were introduced. HuskHomes' own teleport bookkeeping is separate from the external teleport-event hook.

Version-specific source takes precedence over blanket event assumptions: the inspected Folia patch explicitly dispatches `WorldLoadEvent` during initial world setup. This plugin has no WorldLoadEvent, WorldUnloadEvent or PlayerChangedWorldEvent listener.

## Independent RTP Server Selection

`rtp.cross_server` still permits explicit remote RTP destinations. The separate
`rtp.auto_cross_server` setting controls whether commands without a server argument automatically
select from `random_target_servers`. It defaults to `false`, including for upgraded configs, so
Redis can be used without changing `/rtp` or `/rtp <world>` into automatic cross-server requests.
Set it to `true` to restore the previous automatic behavior; Redis and cross-server mode remain required.

Pre-modification review: the relevant chain is `RtpCommand.execute -> validateRtp ->
validateCrossServerRtp / findLocalWorld -> executeRtp`. The change adds only a configuration
predicate over existing settings snapshots. No live Bukkit objects, scheduler boundaries,
mutable shared collections, tasks, or resources are introduced. No new Rules 1-9 violation was
identified; the existing scheduler, teleport and lifecycle paths are unchanged. Runtime Folia
26.3 verification remains deferred to an integration server.

Post-modification review: functionality is limited to automatic destination selection and its
configuration, documentation and tests; scheduling and region ownership are unchanged; no new
tasks, caches, threads or resources require lifecycle cleanup.

## RTP Candidate Queue

The default engine now prepares up to 32 candidates per loaded, unrestricted world. A refill pass
runs every 20 ticks, with one background search in progress across the server by default. Entries
expire after 300 seconds. All five settings are under rtp.queue; see README.md for configuration
and bounds. Empty queues and invalid candidates fall back to fresh generation. Each cached entry
is removed atomically before revalidation, so concurrent requests cannot reserve the same entry.
This does not promise that independent random searches can never choose the same location.

Both cross-server paths use the destination engine: Redis REQUEST_RTP_LOCATION and the
RANDOM_TELEPORT continuation after joining. No player is needed to fill queues or answer Redis
requests. The handler accepts command string payloads and API world payloads. The destination
continuation retains its existing no-transaction behavior to avoid charging twice.

| Classification | Entry and call chain | Context and owner | Boundary values and cleanup | Rules |
| --- | --- | --- | --- | --- |
| must_fix | Repeating refill -> global world enumeration -> random generation -> safe-ground snapshot | Async trigger; global world list; owning region for chunk snapshot | Common World DTOs and numeric candidates only; bounded queue and background concurrency; no player references or chunk tickets | 1, 2, 6, 7, 8 |
| must_fix | Local command / Redis request / inbound continuation -> queued engine -> safety recheck | Concurrent request callbacks; existing region snapshot and entity teleport paths | Synchronized reservation before async checks; expiration, fresh fallback and 30-second search/check timeouts | 2, 6, 8 |
| must_fix | Normal generator retries -> async safe-ground search | Async work and nonblocking future completions | Remove blocking joins; bound radius rejection sampling; stop retries after completion, timeout or close | 1, 8 |
| must_fix | Reload / engine replacement / shutdown -> engine close | Existing lifecycle caller | Cancel repeating/global refill tasks and pending requests; discard queues; ignore late results; preserve custom replacement engines on reload | 2, 8 |
| defer | Existing distribution formula / angle units and maximum-height comparison | Existing random and safe-ground algorithms | Retained to keep this change focused on preparation and cross-server use | Scope |
| uncertain | Chunk load latency, proxy transfer and real Redis delivery | Depends on server load and deployment | No real Folia/proxy/Redis integration run or performance benchmark | 6, 8 |

Post-modification review: the queue adds no commands or permissions and leaves routing, charges,
warmups and broker selection unchanged. All new scheduling uses the existing task wrapper; no
region waits for another region or a future. Background work is paced and bounded, stale worlds
are removed, spawn-center changes invalidate candidates, and reload recreates only built-in
engines. Candidates do not pin chunks, so a cache hit still performs safety checks and may load
a chunk. Existing native event limitations above remain unchanged.

## Dominion RTP Avoidance

Pre-modification review (2026-11-15): Dominion source 1b1d2b2e1f947e08ba7e7c1c033e5f15b55682d3,
API submodule e012204f4e5b845c89b15a475059d5ec72ee5869 (DominionAPI 4.9.7).
The public getDominion(Location) query uses this server's location cache, including child claims;
no remote claim list or database lookup is needed. Its location index is concurrently published.

| Classification | Entry and call chain | Context and owner | Boundary values and cleanup | Rules |
| --- | --- | --- | --- | --- |
| must_fix | Normal search / queue recheck -> resolved safe ground -> Dominion lookup | Async or region completion; lookup scheduled on destination region | Copy coordinates; reject claimed feet/head positions; no player-specific permission bypass | 1, 6, 7 |
| must_fix | RTP execution after warmup / arrival -> final claim recheck -> teleport | Existing event callback -> destination region -> async transaction / entity teleport | Only local RANDOM_TELEPORT targets; do not query a remote world on the source server; reject before local charge | 4, 6, 8 |
| must_fix | Optional hook load/reload/disable -> pending checks | Concurrent tasks and hook lifecycle | Bounded-time checks, cancellable region tasks, false result on missing/failed enabled integration, no retained claim cache | 2, 8 |
| uncertain | Dominion cache update visibility and proxy/Redis/Folia runtime | External plugin and deployment | Uses the public API's current cache view; no atomic claim/teleport transaction or integration-server evidence | 6, 8 |

Post-modification review: safe-ground results are checked during fresh generation, queue refill
and consumption, followed by a final local RTP check after warmup or destination continuation.
Queries use the existing region scheduler with a one-tick delay. The local command's engine
completion explicitly dispatches transaction validation to an async task; successful final checks
also dispatch database/economy work asynchronously before the existing entity teleport path.
Pending claim checks time out and are completed/cancelled on hook unload; no player references,
claim cache, worker thread or chunk ticket is retained. No new native event listeners are added.
Dominion is optional and its API is compile-only in production. Redis replies preserve the RTP
type, so destination continuation selects another checked point without charging twice. Source
and destination HuskHomes installations must both be updated for this Redis behavior.

## Missing Spawn World and Deferred Teleport Failures

Pre-modification review (2026-11-20): the reported Lophine 26.2 stack reaches
`BukkitUser.teleportLocally` from the asynchronous teleport-event callback. The
provided configuration identifies the local server as `sre`, stores `MineKU` in
`spawn.yml`, and disables `cross_server.global_spawn`. Thus `/spawn` resolves a
local destination; enabling cross-server messaging alone does not select a global
spawn. The runtime error means neither the saved UUID nor name resolved locally.
The configuration copy does not establish which worlds were loaded at runtime.

| Classification | Entry and call chain | Context and owner | Boundary values and cleanup | Rules |
| --- | --- | --- | --- | --- |
| must_fix | `/spawn` -> teleport event -> position completion -> local world lookup | Async event callback; platform world registry lookup, no chunk/entity state read | Check the destination before transactions and back-position writes; do not inspect remote worlds on the source server | 6, 8 |
| must_fix | Teleport event / delayed RTP continuation -> expected teleport exception | Async callback has outlived the command's try/catch; feedback belongs to the executor entity | Catch only TeleportationException and schedule feedback through the existing wrapper; no new executor, cache or persistent task | 1, 7, 8 |
| defer | World unload between validation and native teleport; native future completion and transaction rollback | Existing platform teleport scheduling | Preflight is not an atomic world reservation or transaction; native async completion behavior is unchanged | Scope |
| uncertain | Correct local/global spawn coordinates and loaded-world set | Deployment configuration and live server | Reset the local spawn in game, load the intended world, or configure a global spawn warp as appropriate; no coordinate/world-name guesses | 6 |

Post-modification review: Bukkit checks use the existing UUID-first/name-fallback
adapter and only test the registry result; no new region-owned state is accessed.
Fabric delegates to its existing dimension resolver to preserve namespaced IDs.
Remote targets bypass the source's local-world check. Expected callback failures
send the existing localized error through the executor scheduler and do not send
completion feedback or grant invulnerability. Missing-world preflight also avoids
charging, cooldown writes and back-position changes. Unexpected exceptions still
propagate for diagnosis. No native listeners, scheduler primitives, caches or
resource lifecycles were added; the existing one-tick scheduling floor applies.
Commands, permission nodes, configuration keys and user-supplied files are retained.

## Build and Verification

Use JDK 25 for the Paper artifact:

```text
gradlew.bat :paper:build :common:test :bukkit:test --configure-on-demand --no-daemon --console=plain
```

`--configure-on-demand` avoids initializing unrelated Fabric mappings for a Paper-only build. The existing Windows locale test now converts its resource URL through URI, so paths containing spaces work.

The runnable regressions cover stable concurrent player adapters, immutable network player-list snapshots, UUID-based deduplication, completed/cancelled task cleanup, console RTP world permissions, and detached off-owner player snapshots with tick-based refresh. RTP selection regressions cover the new setting's default, serialization and config upgrade, local and automatic Redis routes, explicit destinations with either broker, and disabled prerequisites. MockBukkit tests simulate ownership for the snapshot test; they are not a real Folia runtime test.

Queue regressions additionally cover capacity, concurrent unique reservations, expiration, unsafe
or failed revalidation, empty-queue fallback, generation failures and recovery, background
concurrency/fairness, world removal/restrictions, disabled preparation, custom arguments, close
and late results, Redis string/API-world requests without local players, destination continuation
for both brokers, config upgrades, and reload/custom-engine replacement. Cross-server tests
exercise handlers with simulated transport/scheduling; they do not run a proxy or Redis server.

Dominion regressions cover resolved feet/head checks, delayed queries, missing worlds, disabled
settings, failing/disabled integration, reload cleanup, bounded rejected searches, claims added
after preparation, local and cross-server queue use, Redis reply type preservation, final
checks before local charges, the API entry point, and command completion's async boundary.
These use MockBukkit and a mocked public Dominion API, not a live Dominion/Folia/proxy/Redis stack.

The built-in TPA, warp and home menus have a separate pre/post threading and lifecycle review in
MENU_MERGE.md. Their 84 Bukkit menu regressions cover inventory/input workflows, player/home search, server
alias filters, visible alias configuration upgrades, held-item icons and real SQLite-backed commands. Eight additional storage cases
cover SQLite/H2 cross-connection persistence, ownership, concurrency, deletion and shutdown.
Native skull profile assignment and unsupported item conversion points are stubbed in MockBukkit.
Paper native item components and live MySQL/MariaDB/PostgreSQL were not integration-tested.
Twelve Paper regressions exercise the 26.2.build.129-stable and 26.3.build.49-alpha API shapes.
They cover the modern InventoryView interface, sound-key resolution and all Bukkit method
class/interface references in project classes. The final shaded JAR is audited with
`-Pmenu_audit_jar=<absolute JAR path>`; this option builds the JAR before running the audit.
The audit reproduced the reported Sound.valueOf mismatch before the sound fix. Seven Bukkit
sound cases also test legacy registry keys and namespaced/custom sound names. These checks
do not claim live Shiroha/Folia server verification.
Player search matches name fragments without case sensitivity across eligible local/global snapshots,
retains queries during pagination/refresh and cancels stale private chat inputs on timeout/quit/reload.
Default menu names and message prefixes no longer display plugin branding; command/permission IDs stay unchanged.
Style regressions compare cyu source layouts, migrate all three prior defaults with backups, retain
custom values and test xiaole command/message settings, safe warp names and close switches.

Twelve teleport-failure regressions cover deferred `/spawn` errors before charges or
back-position writes, UUID/name resolution, event cancellation, local/global spawn
routing, disabled cross-server mode, RTP continuation failures, local player targets,
executor-scheduled error feedback and propagation of unexpected exceptions. Five
additional RTP permission cases cover non-operator explicit server/world permissions.

Verified on 2026-11-20: the build command above succeeds; 398 tests (60 common, 326 Bukkit, 12 Paper) pass with no failures, errors, or skips. The Paper JAR contains the queue engine/configuration, Dominion hook, built-in menus and their five YAML configurations plus three style migration baselines, shared menu metadata storage, optional dependency declarations, Java 25 bytecode (class major version 69), and the Folia load marker. It does not bundle Dominion, SkinsRestorer or PlaceholderAPI classes, Kotlin, test libraries or duplicated native Adventure core classes. Fabric lifecycle and world-resolution source were kept in step with the shared API, but Fabric variants were not built in this Paper/Folia task. No live Lophine server test was performed.
Both 26.3 and 26.2 Paper API test runs pass the final shaded-JAR invocation audit.

Artifact: `target/HuskHomes-Paper-4.11-837c175-indev.jar`.

SHA-256: `59dfafebb31ccf9077010f8a0956601967fa9a2be30bc9a4800e1cb8b8fe7a64`.

Before production deployment, verify homes, warps, teleport requests, RTP, disconnects, shutdown, and configured third-party integrations on a separate Folia 26.3 server with representative worlds and players. `folia-supported: true` only permits loading; it does not prove runtime correctness.

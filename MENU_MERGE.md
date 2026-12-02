# Built-in Menu Integration

## Inputs and Scope

Feature references: xiaolehuskhomesmenu 1.1.0 source archive and the supplied
cyuhuskhomes 1.0 decompiled source. Integrate TPA heads/global players, warp lists,
home lists/details/editing, chat confirmation, layouts, optional skins and placeholders.
Keep the existing commands responsible for permissions, limits, economy and teleportation.
The decompiled Kotlin scaffolding is not imported.

## Pre-modification Folia 26.3 Review

| Classification | Entry / call chain | Current context / actual owner | Boundary and cleanup | Rules |
| --- | --- | --- | --- | --- |
| must_fix | Menu command -> database / skin fetch -> inventory open | Command entity -> async IO -> viewer entity | Immutable entries; latest open token; bounded fetches; discard on close/quit/reload | 1, 6, 7, 8 |
| must_fix | Inventory click/drag -> action -> command | Viewer entity; defer inventory changes one tick | Holder identity and owner; cancel item movement, deduplicate clicks; reuse command permissions | 3, 4, 6, 7, 8 |
| must_fix | Async chat -> pending edit/delete -> player command | Chat async -> viewer entity -> existing command async | Concurrent single-use input state; timeout task; removal on quit/reload | 2, 6, 8 |
| must_fix | Placeholder request -> homes snapshot | Caller may be async; database async | UUID-based bounded cache; no live player reads or IO waits; unregister expansion on unload | 2, 6, 8 |
| must_fix | SkinsRestorer -> texture -> skull item | External IO async -> viewer entity | Bounded worker/queue/cache; timeout/fallback; shutdown cancels futures and executor | 1, 6, 8 |
| uncertain | Third-party placeholders/skins and actual inventory packets | External implementation and Folia runtime | Mock tests and source/API review cannot certify a live server | 6, 8 |

No new teleport/respawn/world-change listeners are required. The existing native
event limitations in FOLIA_26_3.md still apply.

## Implementation Review

Functionality: three menu commands and their original aliases/permissions are registered through
HuskHomes' existing command map. Home operations dispatch player commands after a fresh UUID/owner/
name check. Warps use the shared database and normal warp command; players use the existing global
online list, deduplicate by UUID and prefer the current server's record. Menu generation does not
change any RTP routing or Dominion check. No Kotlin runtime, separate HuskHomes API dependency or
second broker is introduced. The default home-detail layout's eight-character row was padded.

Folia/performance: inventories, item metadata, sounds, player commands and permission checks run on
the viewer's entity context. Database work is async, with immutable DTOs returned to an entity task
at least one tick later. Paper uses AsyncChatEvent and the Bukkit fallback uses AsyncPlayerChatEvent;
neither touches inventories from the chat thread. Skin IO uses a bounded 1-8 worker pool and 128
queued requests; both texture and home-placeholder caches cap entries at 4096. No task blocks a
region thread waiting for a future, database or network response. Native skull profile assignment
is tested with a stub because MockBukkit 1.20 does not implement it.

Lifecycle: click/drag movement is cancelled, including shift/number/offhand/drop/double clicks.
Holder identity and one pending click prevent stale/repeated actions. A persistent inventory guard
protects retired menus until their owner scheduler closes them after reload. Sessions and chat
prompts are removed on close/quit/reload, tasks/futures are cancelled, late results are discarded,
and placeholder expansions/listeners/skin executors are unregistered or closed. Config reload
parses before replacement; a parse failure preserves the old manager. Use a full server restart
for plugin-JAR replacement; hot-unloading the entire plugin is not an integration-tested workflow.

## Server Alias Configuration Upgrade

Pre-change review (suggested_fix): hook load/reload -> prepare -> configuration load supplied
the alias default only in memory, leaving it undiscoverable in existing/imported settings.
The path runs during startup or in the existing asynchronous reload task and touches only
configuration data/files; no live player, inventory or region state crosses threads (rules 6/8).

The loader now saves a missing top-level `server-alias` and its comments into
`menus/homes-settings.yml`. Three-pass review: existing configured values/comments are retained,
subsequent loads leave the file unchanged, scheduler ownership is unchanged, and no task/cache/
listener or other lifecycle resource is added. A regression checks persistence, custom settings
and comments, plus preservation of an explicitly configured alias on later loads.

## Modern InventoryView Compatibility

Pre-change review (must_fix): on the reported Shiroha 26.2 runtime, InventoryView is an
interface while the shared Bukkit menu classes were compiled against Spigot 1.20.1's class.
Click/drag -> manager/guard and click/close -> entity callback therefore contain incompatible
virtual calls. Event handlers and scheduled callbacks already run in the viewer's owner
context; fixing the API access must retain that context and the one-tick delay (rules 6/7/8).
Session cancellation and the persistent inventory guard must continue protecting retired menus.

Click/drag now use `InventoryEvent.getInventory()` and delayed click/reload checks use the
menu inventory's viewer list. Post-change three-pass review: all six incompatible call sites
are removed without changing actions or permissions; inventory reads remain on the viewer's
owner context and scheduled actions retain their delay; cancelled sessions and retired-inventory
protection retain their existing cleanup, with no new resources. New Paper API tests reproduced
the original error before the fix and check click/drag behavior plus the compiled menu bytecode.
Additional MockBukkit cases check switching inventories before queued actions or reload cleanup.

Run modern API regressions on the reported 26.2 API shape with
`:paper:test '-Ppaper_test_api_version=26.2.build.129-stable'`, or use the default 26.3 API.
All six tests pass with both API versions; the four event tests reproduced the reported
IncompatibleClassChangeError before the fix and both bytecode checks detected the old calls.
These are API/JVM compatibility tests, not a live Shiroha/Folia server run.

## Cyu Style and Xiaole Features

Scope review: menu configuration -> render/loading/empty/server selection -> player inventory
uses existing owner-scheduled callbacks. Style migration runs during startup or asynchronous
configuration reload, passes configuration snapshots, and creates at most one backup per file.
No new task, event, global cache or live-state transfer is introduced (rules 2/6/7/8).

The supplied cyuhuskhomes YAML is the visual reference: light-blue glass frames, blue glass
page buttons, light-blue beds, 28 inset list slots and four-row home details. The original
home/detail action positions remain, with search/filter/reset in the home footer and the icon
editor at slot 16. TPA, warp and server lists use matching frames and navigation. Home refresh
is at 48, new home at 49, close at 50 and overview at 52. Compact/dense custom lists remain
supported. Loading menus retain destination dimensions, and unavailable page buttons hide.

The bundled `menus/style-v1.yml`, `style-v2.yml` and `style-v3.yml` are migration baselines, not generated user
configurations. Version 4 replaces absent values or exact previous defaults, removes obsolete
unchanged defaults, backs up the source version before writing, and preserves custom values,
comments/actions and warp-specific icons. Partial or invalid materials inherit semantic icons.
Post-change review confirms no new inventory transfer paths, no changes to home/icon ownership
or server routing, and no extra background resources. Regression coverage includes migration
from all three previous styles, backup/idempotence, comparison against the original cyu YAML, partial
material definitions, compact/framed layouts, selected server state and framed warp pagination.
No real Minecraft client or resource-pack rendering session was run.

The xiaole archive's functional surface was compared with the integration:

| Source feature | Integration |
| --- | --- |
| TPA player heads/global online list, show-self | Retained; remote paging/refresh and offline-target validation tested |
| SkinsRestorer timeout/cache/worker settings | Retained with bounded IO; original 1-8 worker range supported |
| Warp database list and per-name icon/name/lore | Retained; partial overrides and default description supported |
| Commands, permissions, aliases, reload completion | Retained; reload uses original configurable messages |
| Open/request/error messages and blank-message suppression | Wired to teleports.yml, including warp load and command failures |
| Custom commands and close-after-action switches | Retained; both states tested for TPA and warp |
| Warp safe identifier and `{name}` command placeholder | Restored; special-character names use UUIDs as core HuskHomes does |
| Pagination/refresh/close and non-multiple menu sizes | Retained; sizes round upward to complete rows, refresh clamps pages |

The original missing-HuskHomes message is irrelevant once these menus are part of HuskHomes.
The cyu presentation intentionally uses 28 inset slots instead of xiaole's dense 45-slot default.
Safety guards still reject inventory transfer clicks; they do not dispatch teleport commands.

## Player Search and Neutral Menu Names

Pre-change review (Folia 26.3): search click -> private chat -> filtered player list -> inventory
runs from the viewer entity into an async text callback and back through the existing entity
scheduler. Only UUID/text cross that boundary; filtering uses immutable player-list entries.
Input state must remain single-use, with owner-thread permission checks, a minimum one-tick
callback delay, and cleanup on timeout/quit/reload/reopen (must_fix, rules 2/6/7/8).
Configuration naming changes run in the existing startup/reload preparation path, carry no
live objects and keep original command/permission/placeholder identifiers (suggested_fix).

TPA now has a spyglass search control and a brush clear control, using case-insensitive literal
player-name substrings across the same eligible local/global list. Filtering precedes pagination
and skin loading. Refresh/paging retain the query; cancellation or oversized input restores the
previous results/page. Empty searches clear the query, and no-match states retain controls.
Search is independent of home-name/server filters. The overview shows matching and total counts.

Default titles, menu message prefixes and command descriptions are unbranded: 玩家传送, 地标传送,
我的家园, 家园设置 and 选择服务器. Style version 4 migrates built-in versions 1-3 plus exact original
cyu titles/prefix, backs up old files and preserves custom text/commands/actions/icons/aliases.

Post-change three-pass review: only player search and menu presentation are changed; no RTP,
broker, teleport policy or permission IDs change. Player/inventory access stays on the owner
thread, and only visible search results trigger existing bounded skin IO. Sessions and input
tasks reuse existing cancellation; no new executor, listener, persistent data or unbounded cache
is introduced. Regressions cover local/remote substrings, literal punctuation, paging/refresh,
cancel/clear, oversized input, permissions, private chat, stale inputs, compact footers and old
configuration migration. MockBukkit discards chest titles, so title tests capture the actual
inventory-creation API argument. Client rendering and a live cross-server stack remain untested.

## Modern Sound Compatibility

Pre-change review (must_fix): inventory click -> one-tick entity callback -> sound playback used
Sound.valueOf compiled against Spigot 1.20.1's enum. Shiroha 26.2 reports an incompatible static
method reference because modern Sound is an interface. The call is already on the player's
owner thread; retain scheduling and session cleanup (rules 6/7/8). Registry metadata is read
at manager construction and stored as an immutable, registry-sized string map, without live
player/world state, background tasks or cross-region access.

Sound names now resolve from registry keys through the stable Keyed interface, and playback uses
the String overload. Existing uppercase names and namespaced/custom keys work without enum calls
or reflective scheduling. Mapping keys to legacy names preserves underscores in experience_orb
and note_block. The compatibility audit reproduced the Sound.valueOf problem before this fix
and inspects all project Bukkit invocations, including static class/interface references.
Post-change review: action order, volume/pitch and command ownership are unchanged; the resolver
has no independent lifecycle resources. API tests and bytecode checks do not certify live audio.

## Verification Scope

### Home search, server filters and held-item icons: pre-change review

| Classification | Entry / chain | Context and owner | Boundary / cleanup | Rules |
| --- | --- | --- | --- | --- |
| must_fix | Search chat -> list/filter/page/detail | Async text -> viewer entity | Immutable query and server ID; session cancellation and input timeout | 2, 6, 7, 8 |
| must_fix | Icon click -> main-hand clone/serialization -> SQL -> render | Viewer entity -> async SQL -> viewer entity | Only encoded text crosses threads; no inventory consumption; owner checked in SQL; discard retired callbacks | 1, 6, 7, 8 |
| must_fix | Alias configuration -> shared storage -> filter labels | Startup/reload IO -> async query -> viewer entity | Alias is presentation only; routing IDs unchanged; snapshots scoped to session | 2, 6, 8 |
| suggested_fix | Existing customized layouts -> new controls | Configuration preparation | Fill unused/decorative slots without overwriting action buttons; reject layouts with no room | 8 |
| uncertain | Native item components and multi-server display | Paper/Folia 26.3 + client/resource pack | Automated tests do not replace live client verification | 6, 8 |

Menu metadata uses separate SQL tables so icon updates cannot overwrite concurrent name,
location, description or privacy changes. Icon rows reference saved-position IDs for deletion
cleanup; aliases persist even while a destination server is offline. All network members
must share the same HuskHomes database/tables, as required by normal cross-server homes.

### Home additions: post-change three-pass review

1. Functionality/scope: home-name search and server selection compose and retain their state
   through paging/details/back. Server IDs remain unchanged in home DTOs and teleport commands;
   only home-menu labels use aliases. Each server publishes its own configured alias, and remote
   aliases remain available while that server is offline. Imported layouts get missing controls
   without replacing existing action buttons or rewriting files, including conflicting symbols.
   Icon updates use an owner-qualified SQL statement in a separate table and cannot overwrite
   concurrent home edits. The existing RTP/broker/Dominion paths are unchanged by these additions.
2. Folia/performance: held-item cloning, serialization/deserialization and rendering run on the
   viewer's owner context. Only encoded strings, UUIDs and immutable search/filter snapshots cross
   into async SQL tasks. Visible-page queries bound icon IO to at most 54 homes (normally 28).
   Paper uses native item bytes; Bukkit uses bounded Base64-encoded YAML. Displayed stacks have
   quantity one and menu name/lore, retaining the other item metadata. Empty hands and oversized
   icons are rejected. No item is consumed, granted, dropped or transferred by these operations.
3. Lifecycle/resources: sessions reuse existing cancellation/timeouts and inventory guards.
   New database operations close statements/result sets and return pooled connections; SQLite's
   shared connection stays open until plugin shutdown. Late menu IO cannot reopen a closed SQLite
   connection. Closing hooks discard pending reload callbacks. Icon rows cascade with saved-position
   deletion. Aliases are persistent configuration records; no extra broker, periodic task, executor
   or unbounded in-memory cache is introduced.

Additional tests cover Chinese/case/color-insensitive search, combination filters, empty results,
selector pagination/back, duplicate/unknown aliases, old-layout upgrades, alias publication on
reload, held-item quantity/model/unbreakable data, icon reset/permissions/corruption/persistence,
and concurrent home edits. SQLite and H2 tests use independent real JDBC connections and reopen
databases to verify persistence, ownership, concurrent writes, page-scoped reads, cascade cleanup
and rejection after close, including configured table-name prefixes.

MockBukkit lacks native material data fixing, item versioning and CraftItemStack conversion;
the item tests stub only these conversion points while exercising real YAML/SQL/menu logic.
MockBukkit's enchantment YAML representation is also incomplete, so enchanted-item serialization
and native Paper NBT/components/head textures require live-server verification. No live
MySQL/MariaDB/PostgreSQL, Minecraft client, Folia server, proxy or Redis integration was run.

Menu tests exercise real SQLite-backed creation, rename, description, relocation, privacy and
confirmed deletion via existing commands. They cover cross-server DTOs and online lists, paging,
aliases/permissions, blocked item movement, stale confirmations, input cancellation/timeout,
late database results after close/quit/reload, manager replacement and texture parsing.
No live Minecraft client, Folia 26.3 server, proxy, Redis, SkinsRestorer backend or PlaceholderAPI
expansion server was run. External placeholder expansions retain their own threading requirements.

Verified on 2026-11-20: `:paper:build :common:test :bukkit:test` succeeds. All 398 tests
(60 common, 326 Bukkit and 12 Paper, including 84 Bukkit menu cases, 7 sound cases and 8 menu-storage cases)
pass without failures/errors/skips. The Paper
artifact includes all menu classes, five menu YAML configurations and all three style migration
baselines, and retains the queue/Dominion code.
The final shaded-JAR invocation audit passes on both 26.3 and 26.2 API test runs.
No SkinsRestorer, PlaceholderAPI, Dominion API, Kotlin or test-library classes are bundled.
Artifact and SHA-256 are recorded in FOLIA_26_3.md.

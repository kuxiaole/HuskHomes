<!--suppress ALL -->
<p align="center">
    <img src="images/banner.png" alt="HuskHomes" />
    <a href="https://github.com/WiIIiam278/HuskHomes/actions/workflows/ci.yml">
        <img src="https://img.shields.io/github/actions/workflow/status/WiIIiam278/HuskHomes/ci.yml?branch=master&logo=github"/>
    </a> 
    <a href="https://repo.william278.net/#/releases/net/william278/huskhomes/">
        <img src="https://repo.william278.net/api/badge/latest/releases/net/william278/huskhomes/huskhomes-common?color=00fb9a&name=Maven&prefix=v" />
    </a> 
    <a href="https://discord.gg/tVYhJfyDWG">
        <img src="https://img.shields.io/discord/818135932103557162.svg?label=&logo=discord&logoColor=fff&color=7389D8&labelColor=6A7EC2" />
    </a> 
    <br/>
    <b>
        <a href="https://modrinth.com/plugin/huskhomes">Modrinth</a>
    </b> —
    <b>
        <a href="https://william278.net/docs/huskhomes/setup">Setup</a>
    </b> — 
    <b>
        <a href="https://william278.net/docs/huskhomes/">Docs</a>
    </b> — 
    <b>
        <a href="https://github.com/WiIIiam278/HuskHomes/issues">Issues</a>
    </b>
</p>
<br/>

**HuskHomes** is a powerful, intuitive and flexible teleportation plugin for _Minecraft: Java Edition_ servers. HuskHomes contains a meaty&mdash;but not bloated&mdash;set of player teleportation features, including set homes, warps, public homes, teleport requests, previous and offline position teleporting&mdash;and more. 

HuskHomes can be used on your Spigot or Fabric server, and with a MySQL Database even works cross-server, letting players teleport across your proxy (Bungee or Velocity) network!  

## Features
**⭐ Works cross-server** &mdash; Let players seamlessly teleport and set homes across your proxies network of servers using MySQL/MariaDB.

**⭐ Zero learning curve** &mdash; Your players already know how to use it! /sethome, /home, /tpa, /rtp—among others—are all built-in and easy-to-use.

**⭐ Quick and beautiful menus** &mdash; Sometimes, simple is better. No monolithic chest GUIs—instead, robust and beautiful interactive chat menus.

**⭐ Great admin features** &mdash; Comes with all the classic admin commands—/tp and /warp—as well as robust tools for managing other players' homes.

**⭐ Plan & Web map plugin hooks** &mdash; Stay in touch with your community through home analytics via Plan and display homes on Dynmap or BlueMap.

**⭐ Extensible API & open-source** &mdash; Still not enough? Extend the plugin with the HuskHomes API. Or, submit a pull request—we're open-source!

## Cross-Server RTP

The message broker and automatic RTP server selection are configured independently. To use Redis
while keeping `/rtp` and `/rtp <world>` on the current server, merge these settings into `config.yml`:

```yaml
cross_server:
  enabled: true
  broker_type: REDIS
  # Keep your existing Redis connection settings here.

rtp:
  cross_server: true
  auto_cross_server: false
  random_target_servers:
    survival:
      - world
```

Explicit destinations such as `/rtp survival world` and `/rtp world survival` still work.
Set `rtp.auto_cross_server: true` to randomly select a configured server when no server argument
is supplied (Redis only). Candidates must list the requested world, which defaults to the player's
current world. The new setting defaults to `false`, including when upgrading an existing config;
set it to `true` to retain the previous automatic Redis RTP behavior. Shared SQL storage, matching
proxy/server IDs, Redis connection details, and the usual RTP permissions are still required.

## RTP Candidate Queue

The built-in RTP engine prepares a bounded queue for each loaded, unrestricted world, even when
the destination server has no players. Add or adjust these settings under the existing rtp section:

```yaml
rtp:
  diagnostics: false
  queue:
    enabled: true
    size: 32
    refill_interval_ticks: 20
    max_concurrent_generations: 1
    max_age_seconds: 300
```

Each refill pass starts at most one search per available worker, rotating between worlds. The
concurrency limit is server-wide and applies to background searches. Queue size is per world;
supported limits are 1-256 candidates, 1-1200 ticks, 1-8 background searches, and 1-86400 seconds.
Out-of-range values are clamped. Cached entries are consumed once and checked again against the
current terrain, world border, unsafe blocks and height settings. An empty queue or failed safety
check falls back to a fresh search; a failed or timed-out search reports the usual RTP failure.

Local RTP, Redis location requests, and explicit cross-server RTP after joining all use the
destination server's queue. API requests using world payloads are also accepted. Install this
build on every destination server where the queue is needed. Queues stay in local memory and
are rebuilt on restart or /huskhomes reload; Redis carries requests and results, not the queue.
The queue does not alter broker selection, auto_cross_server, permissions, charges or warmups.

Preparation can load or generate chunks gradually. Candidates do not keep chunks loaded, so a
cache hit can still need chunk loading and safety checks, as well as the normal proxy transfer.
Set queue.enabled to false to disable preparation. Custom replacement RTP engines keep control
of their own behavior; requests with custom engine arguments bypass the built-in queue.

A 30-second search timeout stops retries and discards late results. A background slot remains
reserved while the server is still loading a chunk, including across built-in engine reloads.
Repeated failures delay further refills for that world. Immediate local and cross-server requests
use a separate path and can still run when background slots are busy.
See [RTP diagnostics](docs/RTP-Diagnostics.md) for request tracing and operational limits.

## Dominion RTP Avoidance

On Bukkit/Paper/Folia, the built-in RTP engine avoids Dominion claims by default when Dominion is
installed on the destination server. Merge this setting into the existing rtp section:

```yaml
rtp:
  avoid_dominion: true
```

The check covers all claims, including parent/child claims and the player's own land, without
an owner, member or administrator bypass. It checks the actual safe-ground result's feet and
head blocks using Dominion's three-dimensional claim boundaries. It does not add a horizontal
buffer around claims. Background generation and fresh searches reject claimed points; consuming
a queued point queries Dominion again, so a newly claimed cached point falls back to a fresh search.
Protection also works with queue.enabled set to false.

Local RTP performs a final claim check after warmup and before local charges/teleportation.
Redis requests are checked on the destination server, even when it has no online players.
Redis replies now retain the RANDOM_TELEPORT type: after a proxy transfer, the existing destination
continuation chooses another checked candidate from its own queue or runs a fresh search. This
also covers explicit cross-server RTP with either broker. Arrival does not charge a second time;
the source server's existing charge policy is unchanged. If the final check rejects the point,
the RTP fails instead of landing inside the claim. Ordinary homes, warps and other teleport types
are unaffected, and the separate auto_cross_server setting is unchanged.

Update HuskHomes on both source and destination servers so Redis replies retain the RTP type.
Install a compatible Dominion on each destination server that needs protection.
A server without Dominion continues normal RTP; an installed but unavailable or
failing Dominion integration rejects RTP destinations while avoidance is enabled. Set
avoid_dominion to false and run /huskhomes reload to opt out. No separate claim cache, remote
database query or player-online requirement is introduced. The integration compiles against the
official DominionAPI 4.9.7, provided by Dominion at runtime; the API is not bundled into HuskHomes.
Checks use Dominion's current cache view, so external claim updates must be visible to its API.

## Built-in Menus

The Paper/Folia/Bukkit plugin now includes the features of the supplied xiaolehuskhomesmenu
1.1.0 and cyuhuskhomes 1.0 add-ons. Stop the server, remove those two standalone JARs, and
replace HuskHomes with this build; keep their data folders for first-start configuration import.
The existing home/warp database is used directly and needs no migration.

| Command | Features | Menu permission |
| --- | --- | --- |
| /tpamenu | Player heads, global online list, TPA requests, pages and refresh | tpamenu.open |
| /warpmenu | Shared warp list, pages, descriptions and per-warp icons | tpamenu.warp.open |
| /cyuhomes or /homemenu | Home list, left-click teleport, right-click details and editing | cyuhuskhomes.use |

Original aliases are retained: xiaolehuskhomesmenu, xiaoletpamenu, tpmenu, tpagui, warpui,
warpgui, chomes and cyuhuskhomes. homesmenu is also accepted. These menu permissions default
to everyone. Reload all menu files with /tpamenu reload or /warpmenu reload (tpamenu.reload),
or /cyuhomes reload (cyuhuskhomes.admin); both reload permissions default to operators.
/huskhomes reload also reloads the menus. The normal /homes and /warps commands are unchanged.

The home detail menu supports rename, description, relocation, public/private status and deletion.
Rename/description use chat input; deletion requires typing the displayed home name. Input can be
cancelled and expires. New homes receive an unused numbered name. Actions run as the player
through existing commands, preserving HuskHomes permissions, home limits, charges, warmups,
cooldowns and cross-server teleportation. A menu permission alone does not grant an edit or
teleport permission. Default commands use the huskhomes namespace. No console commands are run.

Menu configuration is in `plugins/HuskHomes/menus/`:

| File | Content | Imported from, only if destination is absent |
| --- | --- | --- |
| teleports.yml | TPA/warp menus, skins, command templates and warp icon overrides | xiaolehuskhomesmenu/config.yml |
| homes-settings.yml | Home command templates, input limits, name prefix and placeholder cache | cyuhuskhomes/config.yml |
| homes.yml | Home-list layout and items | cyuhuskhomes/menus/homes.yml |
| home-detail.yml | Home detail layout and actions | cyuhuskhomes/menus/home-detail.yml |
| messages.yml | Menu command and home-input messages | cyuhuskhomes/lang/zh_cn.yml |

The source layout syntax, actions, color codes and item variables are retained. Home/warp items
also expose the destination server. Existing menu files are never overwritten by the importer.
The imported command templates remain unchanged; change them to namespaced HuskHomes commands
when another plugin overrides the same command. Menu feedback relies on the actual HuskHomes
command result instead of announcing success before the command executes.

SkinsRestorer remains optional for offline-mode head textures. The integration uses the public
15.x API (compiled against 15.0.0; used signatures also checked against 15.12.5); it is not bundled.
Skin IO has bounded concurrency, queue size, cache size and an opening timeout. Without a resolved
texture the player head still opens normally. PlaceholderAPI remains optional. The original
`%cyuhuskhomes_home_count%`, `%cyuhuskhomes_homes%`, `%cyuhuskhomes_public_homes%`,
`%cyuhuskhomes_private_homes%`, `%cyuhuskhomes_home_names%`, `%cyuhuskhomes_first_home%`,
`%cyuhuskhomes_last_home%` and `%cyuhuskhomes_status%` placeholders are retained.
Their asynchronous cache does not block a placeholder caller. These home variables also work
inside the menus without PlaceholderAPI; other installed expansions require PlaceholderAPI.

Use the same build on servers where these menus are needed. Cross-server online-player discovery
still depends on HuskHomes' configured broker and proxy; the menu does not introduce another
transport. Detailed threading and regression notes are in [MENU_MERGE.md](MENU_MERGE.md).

### Home Search, Server Filters and Custom Icons

Open `/homemenu` (or `/cyuhomes`). The home list includes:

- **Search**: left-click and enter a home-name keyword in chat. Matching ignores case and
  legacy color codes. Right-click clears the search; `cancel` keeps the previous query.
- **Server filter**: left-click to select a destination server by its display alias; right-click
  shows all servers. Search and server filters can be combined and survive paging and returning
  from home details. The clear button resets both conditions.
- **Home icon**: right-click a home to open its settings, then left-click the icon button to
  use the item in your main hand. Right-click that button to restore the configured default.
  Items are never consumed or granted. Editing an icon requires `huskhomes.command.edithome`
  as well as the normal menu permission.

Set the following independently on **each backend server** in
`plugins/HuskHomes/menus/homes-settings.yml`:

```yaml
server-alias: "生存一区"
```

After editing, run `/cyuhomes reload` on that server (requires `cyuhuskhomes.admin`).
On startup or menu reload, existing configurations missing this top-level key receive
`server-alias: ''` and its explanatory comments; existing values are kept. You can also add it
manually without replacing the file. Do not change
`server.yml`'s routing ID. Each server publishes only its own alias into the shared HuskHomes
database. Other servers read that alias when opening/refreshing the menu, even if the destination
is offline. No extra Redis channel or plugin-message traffic is needed; both broker modes work.
Missing aliases display as an unnamed server, with numbered labels for duplicate names.

Icons are stored alongside the shared home data and loaded only for the current page. Paper/Folia
uses native item serialization for model data, item components, head textures, enchants and plugin
metadata; the menu overlays the home name/lore and displays one item. Matching resource packs and
compatible item/server versions are needed to display the same custom model on every backend.
Encoded icons above 48,000 characters are rejected; corrupt/unsupported icons fall back to the
default. The Bukkit fallback uses Bukkit YAML item serialization instead of native Paper bytes.

The menu creates two additive tables, based on your configured table names:
`<saved_position_data>_menu_icons` and `<meta_data>_menu_servers`. Include them in database backups.
Icon writes check ownership in SQL and never rewrite the home's other fields. Deleting a home's
saved position cascades to its icon. Use the updated plugin on all servers that display these menus.

The default menus follow the supplied cyuhuskhomes style: light-blue glass frames, blue glass
page buttons, light-blue beds and a four-row home-detail menu. Lists use cyu's 28 inset slots.
Home search/filter/reset use spyglass/hopper/brush icons in the bottom row; the centered new-home
button stays in its original position. The icon editor uses a glow item frame. Server selection
retains aliases and the selected beacon. Display tooltips hide equipment/enchantment details
without changing stored item data.

Style version 4 upgrades missing values and values matching the version 1, 2 or 3 built-in defaults.
Before writing, the original file is saved beside it as `<filename>.style-v<previous-version>.bak`;
customized values, commands, warp overrides and server aliases are preserved. No file deletion is required.
Default player-facing titles are 玩家传送, 地标传送, 我的家园, 家园设置 and 选择服务器;
menu messages use a neutral 传送 prefix. The original cyu titles/prefix are also migrated.
Plugin IDs, command aliases, permissions and compatibility placeholders remain unchanged.
TPA/warp list density remains configurable with `player-slots`/`warp-slots` and `content-border`;
the server picker is styled in `teleports.yml` under `server-menu`.

The xiaole TPA/warp features are retained within this style: global player heads, optional
SkinsRestorer textures, show-self and close-after-action switches, pagination/refresh, original
command aliases/permissions/reload, configurable messages and per-warp material/name/lore overrides.
Warp command templates support both `{warp}` (the safe identifier) and `{name}` (display name).
Teleport permissions, warmups, charges and cross-server routing remain with HuskHomes commands.
Menu sounds accept both legacy names such as `UI_BUTTON_CLICK` and namespaced sound keys.

### Player Teleport Search

Open `/tpamenu` and left-click the spyglass to enter part of a player name in chat.
Matching is case-insensitive, trims surrounding whitespace and uses literal substring matching,
not regular expressions or typo correction. It covers the same eligible local and cross-server
online-player snapshot as the original menu; existing show-self/visibility rules still apply.
Search text is consumed privately instead of being broadcast.

Paging and refresh retain the query. Right-click the spyglass or click the brush to clear it;
an empty input also clears it. The configured cancel word (default `cancel`) returns to the
previous results/page. A fresh menu open starts unfiltered. Empty results retain search and
clear controls, and the overview shows matched and total eligible player counts.
The new items live under `items.search`, `items.clear-search` and `items.no-match` in
`menus/teleports.yml`; `input-player-search` is in `menus/messages.yml`. Input timeout,
cancel word and maximum search length reuse `menus/homes-settings.yml`.

Custom layouts receive missing controls in unused or decorative slots without replacing
existing action buttons. A fully occupied list may donate its last home slot;
an entirely full detail layout must free a slot. Layout actions are `[search_homes]`,
`[filter_server]`, `[clear_filters]` and `[home_icon]`. Home-menu `{server}` now shows the
alias; `{search}`, `{server_filter}` and `{count}` describe the active filters.

## Development
To build HuskHomes, simply run the following in the root of the repository (building the Paper and 26.x Fabric modules requires Java 25):

```bash
./gradlew clean build
```

For the Paper/Folia 26.3 artifact and shared tests without initializing Fabric mappings:

```bash
./gradlew :paper:build :common:test :bukkit:test --configure-on-demand
```

See [Folia 26.3 compatibility notes](FOLIA_26_3.md) for the selected upstream fixes, threading changes, and native event limitations.

## License
HuskHomes is licensed under the Apache 2.0 license.

- [License](https://github.com/WiIIiam278/HuskHomes/blob/master/LICENSE)

## Translations
Translations of the plugin locales are welcome to help make the plugin more accessible. Please submit a pull request with your translations as a `.yml` file.

- [Locales Directory](https://github.com/WiIIiam278/HuskHomes/tree/master/common/src/main/resources/locales)
- [English Locales](https://github.com/WiIIiam278/HuskHomes/tree/master/common/src/main/resources/locales/en-gb.yml)

## Links
- [Docs](https://william278.net/docs/huskhomes/) &mdash; Read the plugin documentation!
- [Modrinth](https://modrinth.com/plugin/huskhomes) &mdash; View the plugin Modrinth page (Also: [Spigot](https://www.spigotmc.org/resources/huskhomes.83767/), [Polymart](https://polymart.org/resource/huskhomes.284/), [Hangar](https://hangar.papermc.io/William278/HuskHomes), & [CurseForge](https://www.curseforge.com/minecraft/mc-mods/huskhomes/))
- [Issues](https://github.com/WiIIiam278/HuskHomes/issues) &mdash; File a bug report or feature request
- [Discord](https://discord.gg/tVYhJfyDWG) &mdash; Get help, ask questions
- [bStats](https://bstats.org/plugin/bukkit/HuskHomes/8430) &mdash; View plugin metrics

---
&copy; [William278](https://william278.net/), 2025. Licensed under the Apache-2.0 License.

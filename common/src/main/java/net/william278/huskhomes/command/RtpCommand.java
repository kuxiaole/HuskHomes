/*
 * This file is part of HuskHomes, licensed under the Apache License 2.0.
 *
 *  Copyright (c) William278 <will27528@gmail.com>
 *  Copyright (c) contributors
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package net.william278.huskhomes.command;

import net.william278.huskhomes.HuskHomes;
import net.william278.huskhomes.network.Broker;
import net.william278.huskhomes.network.Message;
import net.william278.huskhomes.network.Payload;
import net.william278.huskhomes.position.Position;
import net.william278.huskhomes.position.World;
import net.william278.huskhomes.teleport.Teleport;
import net.william278.huskhomes.teleport.TeleportBuilder;
import net.william278.huskhomes.user.CommandUser;
import net.william278.huskhomes.user.OnlineUser;
import net.william278.huskhomes.util.TransactionResolver;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;

public class RtpCommand extends Command implements UserListTabCompletable {

    protected RtpCommand(@NotNull HuskHomes plugin) {
        super(
                List.of("rtp"),
                "[player] [<server> <world>|<world> [server]|<world>]",
                plugin
        );

        addAdditionalPermissions(Map.of(
                "other", true
        ));
    }

    @Override
    public void execute(@NotNull CommandUser executor, @NotNull String[] args) {
        final Optional<OnlineUser> exactTeleporter = args.length > 0
                ? plugin.getOnlineUserExact(args[0]) : Optional.empty();
        final boolean serverWorldSyntax = isServerWorldPair(args);
        final Optional<OnlineUser> optionalTeleporter = exactTeleporter.or(() ->
                args.length > 0 && !isKnownServer(args[0]) && !serverWorldSyntax
                        ? plugin.getOnlineUser(args[0]) : Optional.empty());
        final boolean selfTargetSyntax = optionalTeleporter.isEmpty() && executor instanceof OnlineUser
                && (args.length == 0 || (args.length == 1 && isKnownServer(args[0]))
                || serverWorldSyntax);

        final OnlineUser teleporter;
        final int targetStart;
        if (selfTargetSyntax) {
            teleporter = (OnlineUser) executor;
            targetStart = 0;
        } else if (optionalTeleporter.isPresent()) {
            teleporter = optionalTeleporter.get();
            targetStart = 1;
        } else if (executor instanceof OnlineUser online && args.length == 1) {
            // A single unknown argument from a player is treated as a world name.
            teleporter = online;
            targetStart = 0;
        } else {
            if (args.length == 0) {
                plugin.getLocales().getLocale("error_invalid_syntax", getUsage())
                        .ifPresent(executor::sendMessage);
            } else {
                plugin.getLocales().getLocale("error_player_not_found", args[0])
                        .ifPresent(executor::sendMessage);
            }
            return;
        }

        final String[] targetArgs = Arrays.copyOfRange(args, targetStart, args.length);
        final Optional<RtpTarget> target = parseTarget(teleporter, targetArgs);
        if (target.isEmpty()) {
            plugin.getLocales().getLocale("error_invalid_syntax", getUsage())
                    .ifPresent(executor::sendMessage);
            return;
        }

        validateRtp(teleporter, executor, target.get().worldName(), target.get().serverName())
                .ifPresent(destination -> executeRtp(teleporter, executor, destination.world(), destination.server(),
                        destination.explicitServer(), args));
    }

    private boolean isServerWorldPair(@NotNull String[] args) {
        if (args.length != 2) {
            return false;
        }
        final boolean firstIsServer = isKnownServer(args[0]);
        final boolean secondIsServer = isKnownServer(args[1]);
        return firstIsServer != secondIsServer;
    }

    @NotNull
    private Optional<RtpTarget> parseTarget(@NotNull OnlineUser teleporter, @NotNull String[] args) {
        final String currentWorld = teleporter.getPosition().getWorld().getName();
        return switch (args.length) {
            case 0 -> Optional.of(new RtpTarget(normalizeWorldName(currentWorld), null));
            case 1 -> {
                final String server = resolveServer(args[0]);
                yield server == null
                        ? Optional.of(new RtpTarget(normalizeWorldName(args[0]), null))
                        : Optional.of(new RtpTarget(normalizeWorldName(currentWorld), server));
            }
            case 2 -> {
                final String firstServer = resolveServer(args[0]);
                final String secondServer = resolveServer(args[1]);
                if (firstServer != null && secondServer == null) {
                    yield Optional.of(new RtpTarget(normalizeWorldName(args[1]), firstServer));
                }
                if (firstServer == null && secondServer != null) {
                    yield Optional.of(new RtpTarget(normalizeWorldName(args[0]), secondServer));
                }
                yield Optional.empty();
            }
            default -> Optional.empty();
        };
    }

    @Nullable
    private String resolveServer(@NotNull String name) {
        if (plugin.getServerName().equalsIgnoreCase(name)) {
            return plugin.getServerName();
        }
        return plugin.getSettings().getRtp().getRandomTargetServers().keySet().stream()
                .filter(server -> server.equalsIgnoreCase(name))
                .findFirst().orElse(null);
    }

    private boolean isKnownServer(@NotNull String name) {
        return resolveServer(name) != null;
    }

    @NotNull
    private Optional<World> findLocalWorld(@NotNull String name) {
        final String normalizedName = normalizeWorldName(name);
        return plugin.getWorlds().stream()
                .filter(world -> normalizeWorldName(world.getName()).equals(normalizedName))
                .findFirst();
    }

    private boolean isLocalWorld(@NotNull String name) {
        return findLocalWorld(name).isPresent();
    }

    private boolean isConfiguredWorld(@NotNull String name) {
        final String normalizedName = normalizeWorldName(name);
        return plugin.getSettings().getRtp().getRandomTargetServers().values().stream()
                .filter(Objects::nonNull)
                .flatMap(Collection::stream)
                .map(RtpCommand::normalizeWorldName)
                .anyMatch(normalizedName::equals);
    }

    @NotNull
    private List<String> getConfiguredWorlds(@NotNull String server) {
        return plugin.getSettings().getRtp().getRandomTargetServers().entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase(server))
                .map(Map.Entry::getValue)
                .filter(Objects::nonNull)
                .flatMap(Collection::stream)
                .distinct()
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();
    }

    @NotNull
    private static String normalizeWorldName(@NotNull String name) {
        return name.toLowerCase(Locale.ENGLISH).replace("minecraft:", "");
    }

    private record RtpTarget(@NotNull String worldName, @Nullable String serverName) {
    }

    private record RtpDestination(@NotNull World world, @Nullable String server, boolean explicitServer) {
    }

    @Nullable
    @Override
    public List<String> suggest(@NotNull CommandUser user, @NotNull String[] args) {
        final boolean hasOtherPermission = user.hasPermission(getPermission("other"));
        final boolean firstIsPlayer = args.length > 0 && plugin.getOnlineUserExact(args[0]).isPresent();
        final int targetStart = firstIsPlayer ? 1 : 0;
        if (args.length == 0) {
            return hasOtherPermission
                    ? UserListTabCompletable.super.suggest(user, args)
                    : user instanceof OnlineUser online ? List.of(online.getName()) : List.of();
        }
        if (args.length == 1 && !firstIsPlayer) {
            final List<String> suggestions = new ArrayList<>();
            if (hasOtherPermission) {
                suggestions.addAll(plugin.getUserList().stream().map(net.william278.huskhomes.user.User::getName).toList());
            } else if (user instanceof OnlineUser online) {
                suggestions.add(online.getName());
            }
            suggestions.addAll(getTargetServers().stream()
                    .filter(server -> user.hasPermission(getPermission(server)))
                    .toList());
            suggestions.addAll(getTargetWorlds().stream()
                    .filter(world -> user.hasPermission(getPermission(world)))
                    .toList());
            final String input = args[0].toLowerCase(Locale.ENGLISH);
            return suggestions.stream()
                    .filter(suggestion -> suggestion.toLowerCase(Locale.ENGLISH).startsWith(input))
                    .distinct()
                    .toList();
        }

        final int targetIndex = args.length - targetStart - 1;
        final String input = args[args.length - 1].toLowerCase(Locale.ENGLISH);
        final List<String> servers = getTargetServers().stream()
                .filter(server -> user.hasPermission(getPermission(server)))
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();
        final List<String> worlds = getTargetWorlds().stream()
                .filter(world -> user.hasPermission(getPermission(world)))
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();

        // First target argument can be a server or a world. After one target,
        // complete the missing counterpart in either order.
        final List<String> suggestions;
        if (targetIndex == 0) {
            suggestions = new ArrayList<>(servers);
            suggestions.addAll(worlds);
        } else if (targetIndex == 1) {
            final String previous = args[args.length - 2];
            if (isKnownServer(previous)) {
                final String server = resolveServer(previous);
                suggestions = server == null ? List.of() : getWorldsForServer(server, user);
            } else if (isLocalWorld(previous) || isConfiguredWorld(previous)) {
                suggestions = getServersForWorld(previous, user);
            } else {
                suggestions = List.of();
            }
        } else {
            suggestions = List.of();
        }
        return suggestions.stream()
                .filter(suggestion -> suggestion.toLowerCase(Locale.ENGLISH).startsWith(input))
                .toList();
    }

    @NotNull
    private List<String> getTargetServers() {
        final List<String> servers = new ArrayList<>();
        if (isCrossServerRtpAvailable()) {
            servers.addAll(plugin.getSettings().getRtp().getRandomTargetServers().keySet());
        }
        servers.add(plugin.getServerName());
        return servers.stream().distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    @NotNull
    private List<String> getTargetWorlds() {
        final List<String> worlds = new ArrayList<>(plugin.getWorlds().stream()
                .filter(world -> !plugin.getSettings().getRtp().isWorldRtpRestricted(world))
                .map(World::getName)
                .toList());
        if (isCrossServerRtpAvailable()) {
            plugin.getSettings().getRtp().getRandomTargetServers().values().stream()
                    .filter(Objects::nonNull)
                    .flatMap(Collection::stream)
                    .distinct()
                    .filter(world -> !isWorldRtpRestricted(world))
                    .forEach(worlds::add);
        }
        return worlds.stream().distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    @NotNull
    private List<String> getWorldsForServer(@NotNull String server, @NotNull CommandUser user) {
        if (server.equalsIgnoreCase(plugin.getServerName())) {
            return plugin.getWorlds().stream()
                    .filter(world -> !plugin.getSettings().getRtp().isWorldRtpRestricted(world))
                    .map(World::getName)
                    .filter(world -> user.hasPermission(getPermission(world)))
                    .distinct()
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .toList();
        }
        if (!isCrossServerRtpAvailable()) {
            return List.of();
        }
        return getConfiguredWorlds(server).stream()
                .filter(world -> !isWorldRtpRestricted(world))
                .filter(world -> user.hasPermission(getPermission(world)))
                .toList();
    }

    @NotNull
    private List<String> getServersForWorld(@NotNull String worldName, @NotNull CommandUser user) {
        final String normalizedWorldName = normalizeWorldName(worldName);
        final List<String> servers = new ArrayList<>();
        if (isLocalWorld(worldName) && user.hasPermission(getPermission(plugin.getServerName()))) {
            servers.add(plugin.getServerName());
        }
        if (isCrossServerRtpAvailable()) {
            plugin.getSettings().getRtp().getRandomTargetServers().entrySet().stream()
                    .filter(entry -> entry.getValue() != null && entry.getValue().stream()
                            .map(RtpCommand::normalizeWorldName)
                            .anyMatch(normalizedWorldName::equals))
                    .map(Map.Entry::getKey)
                    .filter(server -> user.hasPermission(getPermission(server)))
                    .forEach(servers::add);
        }
        return servers.stream().distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    private boolean isCrossServerRtpAvailable() {
        return plugin.getSettings().getRtp().isCrossServer()
                && plugin.getSettings().getCrossServer().isEnabled()
                && plugin.getBroker().isPresent();
    }

    private boolean isWorldRtpRestricted(@NotNull String worldName) {
        return plugin.getSettings().getRtp().isWorldRtpRestricted(World.from(normalizeWorldName(worldName)));
    }

    /**
     * Validates that a random teleport operation is valid.
     *
     * @param teleporter   The player being teleported
     * @param executor     The player executing the command
     * @param worldName    The world name to teleport to
     * @param targetServer The server name to teleport to (optional)
     * @return A pair of the target world and server to use for teleportation, if valid
     */
    private Optional<RtpDestination> validateRtp(@NotNull OnlineUser teleporter, @NotNull CommandUser executor,
                                                  @NotNull String worldName, @Nullable String targetServer) {
        // Check permissions if the user is being teleported by another player
        if (!executor.equals(teleporter) && !executor.hasPermission(getPermission("other"))) {
            plugin.getLocales().getLocale("error_no_permission")
                    .ifPresent(executor::sendMessage);
            return Optional.empty();
        }

        final boolean differentWorld = !normalizeWorldName(worldName)
                .equals(normalizeWorldName(teleporter.getPosition().getWorld().getName()));
        final boolean remoteServer = targetServer != null
                && !teleporter.getPosition().getServer().equalsIgnoreCase(targetServer);

        // Users can always RTP within the world and server they're currently on
        if (differentWorld || remoteServer) {
            if (differentWorld &&
                    !executor.hasPermission(getPermission(worldName))) {
                plugin.getLocales().getLocale("error_no_permission")
                        .ifPresent(executor::sendMessage);
                return Optional.empty();
            }

            if (remoteServer &&
                    !executor.hasPermission(getPermission(targetServer))) {
                plugin.getLocales().getLocale("error_no_permission")
                        .ifPresent(executor::sendMessage);
                return Optional.empty();
            }
        }

        final boolean crossServerAvailable = plugin.getSettings().getCrossServer().isEnabled()
                && plugin.getBroker().isPresent();

        // An explicitly selected remote server requires cross-server RTP and a broker.
        if (remoteServer && (!plugin.getSettings().getRtp().isCrossServer() || !crossServerAvailable)) {
            plugin.getLocales().getLocale("error_invalid_server")
                    .ifPresent(executor::sendMessage);
            return Optional.empty();
        }

        // An explicit reference to this server is just a local RTP request. It must not
        // require this server to be listed in random_target_servers.
        if (!remoteServer && targetServer != null) {
            targetServer = plugin.getServerName();
        }

        // Automatic server selection is opt-in and requires Redis. Explicit remote destinations
        // remain available with either broker regardless of the automatic selection setting.
        final boolean automaticRedisRtp = targetServer == null
                && plugin.getSettings().getRtp().isCrossServer()
                && plugin.getSettings().getRtp().isAutoCrossServer()
                && crossServerAvailable
                && plugin.getSettings().getCrossServer().getBrokerType() == Broker.Type.REDIS;
        if ((remoteServer || automaticRedisRtp) && plugin.getSettings().getRtp().isCrossServer()
                && crossServerAvailable) {
            final Optional<RtpDestination> target = validateCrossServerRtp(executor, worldName, targetServer);
            if (target.isPresent() && !plugin.validateTransaction(
                    teleporter, TransactionResolver.Action.RANDOM_TELEPORT, target.get().world())) {
                return Optional.empty();
            }
            return target;
        }

        // Find the local world
        final Optional<World> localWorld = findLocalWorld(worldName);
        if (localWorld.isEmpty()) {
            plugin.getLocales().getLocale("error_invalid_world", worldName)
                    .ifPresent(executor::sendMessage);
            return Optional.empty();
        }

        // Check the local world is not restricted
        if (plugin.getSettings().getRtp().isWorldRtpRestricted(localWorld.get())) {
            plugin.getLocales().getLocale("error_rtp_restricted_world")
                    .ifPresent(executor::sendMessage);
            return Optional.empty();
        }

        // Check they have sufficient funds for the target world
        if (!plugin.validateTransaction(teleporter, TransactionResolver.Action.RANDOM_TELEPORT, localWorld.get())) {
            return Optional.empty();
        }
        return Optional.of(new RtpDestination(localWorld.get(), targetServer, targetServer != null));
    }

    /**
     * Validates the RTP target world and server based on arguments, ensuring the server contains the target world.
     * - If no server is specified, randomly selects a server containing the world.
     * - Returns both the validated world and server as a pair.
     *
     * @param executor     The player executing the command
     * @param worldName    The world name to teleport to
     * @param targetServer The server name to teleport to (optional)
     * @return A pair of the target world and server to use for teleportation, if valid
     */
    private Optional<RtpDestination> validateCrossServerRtp(CommandUser executor, String worldName,
                                                             String targetServer) {
        // Get a list of servers that have the specified world
        Map<String, List<String>> randomTargetServers = plugin.getSettings().getRtp().getRandomTargetServers();
        final String normalizedWorldName = normalizeWorldName(worldName);
        List<String> eligibleServers = randomTargetServers.entrySet().stream()
                .filter(entry -> entry.getValue() != null && entry.getValue().stream()
                        .map(RtpCommand::normalizeWorldName)
                        .anyMatch(normalizedWorldName::equals))
                .map(Map.Entry::getKey)
                .toList();

        // If targetServer is specified, validate it; otherwise, pick a random eligible server
        String selectedServer = targetServer != null ? resolveServer(targetServer) :
                (!eligibleServers.isEmpty()
                        ? eligibleServers.get(java.util.concurrent.ThreadLocalRandom.current()
                        .nextInt(eligibleServers.size())) : null);

        // If no server found or the specified server is invalid, return an error
        if (selectedServer == null || (targetServer != null && !eligibleServers.stream()
                .anyMatch(server -> server.equalsIgnoreCase(selectedServer)))) {
            plugin.getLocales().getLocale(targetServer == null ? "error_invalid_world" : "error_invalid_server")
                    .ifPresent(executor::sendMessage);
            return Optional.empty();
        }

        Optional<World> targetWorld = plugin.getWorlds().stream()
                .filter(world -> normalizeWorldName(world.getName()).equals(normalizedWorldName))
                .findFirst()
                .or(() -> Optional.of(World.from(
                        normalizedWorldName,
                        new UUID(0, 0),
                        World.Environment.match(normalizedWorldName))));

        if (targetWorld.isPresent() && plugin.getSettings().getRtp().isWorldRtpRestricted(targetWorld.get())) {
            plugin.getLocales().getLocale("error_rtp_restricted_world")
                    .ifPresent(executor::sendMessage);
            return Optional.empty();
        }

        return targetWorld.map(world -> new RtpDestination(world, selectedServer, targetServer != null));
    }

    /**
     * Executes the RTP, handling both local and cross-server teleportation.
     * Uses the validated world-server pair from validateRtp.
     *
     * @param teleporter   The player to teleport
     * @param executor     The player executing the command
     * @param world        The validated world to teleport to
     * @param targetServer The validated server to teleport to
     * @param args         Arguments to pass to the RTP engine
     */
    private void executeRtp(@NotNull OnlineUser teleporter, @NotNull CommandUser executor,
                            @NotNull World world, @Nullable String targetServer, boolean explicitServer,
                            @NotNull String[] args) {
        // Generate a random position
        plugin.getLocales().getLocale("teleporting_random_generation")
                .ifPresent(teleporter::sendMessage);

        if (targetServer != null && !targetServer.equalsIgnoreCase(plugin.getServerName())
                && explicitServer) {
            // Store a placeholder position so the normal cross-server teleport state can move the
            // player first. The target server generates the actual safe RTP position after joining.
            final Position pendingRtp = Position.at(0d, 128d, 0d, world, targetServer);
            Teleport.builder(plugin)
                    .teleporter(teleporter)
                    .type(Teleport.Type.RANDOM_TELEPORT)
                    .actions(TransactionResolver.Action.RANDOM_TELEPORT)
                    .transactionWorld(world)
                    .target(pendingRtp)
                            .buildAndComplete(false);
            return;
        }

        if (targetServer != null && !targetServer.equalsIgnoreCase(plugin.getServerName())
                && plugin.getSettings().getRtp().isCrossServer()
                && plugin.getSettings().getCrossServer().isEnabled()
                && plugin.getSettings().getCrossServer().getBrokerType() == Broker.Type.REDIS) {
            plugin.getBroker().ifPresent(b -> Message.builder()
                    .type(Message.MessageType.REQUEST_RTP_LOCATION)
                    .target(targetServer, Message.TargetType.SERVER)
                    .payload(Payload.string(world.getName()))
                    .build().send(b, teleporter));
            return;
        }

        performLocalRTP(teleporter, executor, world, new String[0]);
    }

    /**
     * Performs the RTP locally.
     *
     * @param teleporter person to teleport
     * @param executor   the person executing the teleport
     * @param world      the world to teleport to
     * @param args       rtp engine args
     */
    private void performLocalRTP(@NotNull OnlineUser teleporter, @NotNull CommandUser executor,
                                 @NotNull World world, @NotNull String[] args) {
        plugin.getRandomTeleportEngine()
                .getRandomPosition(world, args)
                .thenAccept(position -> plugin.runAsync(() -> {
                    if (position.isEmpty()) {
                        plugin.getLocales().getLocale("error_rtp_randomization_timeout")
                                .ifPresent(executor::sendMessage);
                        return;
                    }

                    // Build and execute the teleport
                    final TeleportBuilder builder = Teleport.builder(plugin)
                            .teleporter(teleporter)
                            .type(Teleport.Type.RANDOM_TELEPORT)
                            .actions(TransactionResolver.Action.RANDOM_TELEPORT)
                            .transactionWorld(position.get().getWorld())
                            .target(position.get());
                    builder.buildAndComplete(executor.equals(teleporter), args);
                }));
    }
}

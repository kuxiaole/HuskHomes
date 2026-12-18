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

package net.william278.huskhomes.teleport;

import lombok.AllArgsConstructor;
import lombok.Getter;
import net.william278.huskhomes.HuskHomes;
import net.william278.huskhomes.command.BackCommand;
import net.william278.huskhomes.config.Settings;
import net.william278.huskhomes.event.ITeleportEvent;
import net.william278.huskhomes.network.Message;
import net.william278.huskhomes.network.Payload;
import net.william278.huskhomes.network.PluginMessageBroker;
import net.william278.huskhomes.position.Position;
import net.william278.huskhomes.position.World;
import net.william278.huskhomes.user.OnlineUser;
import net.william278.huskhomes.util.TransactionResolver;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * Represents the process of a {@link Teleportable} being teleported to a {@link Target}.
 *
 * @see Teleport#builder(HuskHomes)
 */
@Getter
public class Teleport implements Completable {

    protected final HuskHomes plugin;
    protected final OnlineUser executor;
    protected final Teleportable teleporter;
    protected final Target target;
    protected final Type type;
    protected final List<TransactionResolver.Action> actions;
    @Nullable
    protected final World transactionWorld;
    private final boolean async;
    protected final boolean updateLastPosition;

    protected Teleport(@NotNull OnlineUser executor, @NotNull Teleportable teleporter, @NotNull Target target,
                       @NotNull Type type, boolean updateLastPosition,
                       @NotNull List<TransactionResolver.Action> actions, @Nullable World transactionWorld,
                       @NotNull HuskHomes plugin) {
        this.plugin = plugin;
        this.executor = executor;
        this.teleporter = teleporter;
        this.target = target;
        this.type = type;
        this.actions = actions;
        this.transactionWorld = transactionWorld;
        this.async = plugin.getSettings().getGeneral().isTeleportAsync();
        this.updateLastPosition = updateLastPosition && plugin.getCommand(BackCommand.class)
                .map(command -> executor.hasPermission(command.getPermission())
                        && executor.hasPermission(command.getPermission("previous")))
                .orElse(false);
    }

    @NotNull
    public static TeleportBuilder builder(@NotNull HuskHomes plugin) {
        return new TeleportBuilder(plugin);
    }

    /**
     * Execute a teleport, throwing a {@link TeleportationException} if it fails.
     *
     * @throws TeleportationException if the teleport fails for some reason.
     */
    public void execute() throws TeleportationException {
        if (!teleporter.isValid()) {
            throw new TeleportationException(TeleportationException.Type.TELEPORTER_INVALID, plugin);
        }

        validateTransactions();
        resolveLocalTeleporter().ifPresentOrElse(this::executeLocal, this::executeRemote);
    }

    private void executeLocal(@NotNull OnlineUser teleporter) throws TeleportationException {
        if (target instanceof Username username) {
            final Optional<OnlineUser> localTarget = username.name().equals("@s")
                    ? Optional.of(executor) : username.findLocally(plugin);
            if (localTarget.isPresent()) {
                fireEvent((event) -> {
                    final Position destination = localTarget.get().getPosition();
                    validateLocalWorld(destination);
                    performTransactions();
                    if (updateLastPosition && canReturnToWorld(teleporter)) {
                        plugin.getDatabase().setLastPosition(teleporter, teleporter.getPosition());
                    }
                    teleporter.teleportLocally(destination, async);
                    this.displayTeleportingComplete(teleporter);
                    teleporter.handleInvulnerability();
                });
                return;
            }

            if (plugin.getSettings().getCrossServer().isEnabled()) {
                fireEvent((event) -> {
                    performTransactions();
                    plugin.getBroker().ifPresent(b -> Message.builder()
                            .type(Message.MessageType.TELEPORT_TO_NETWORKED_POSITION)
                            .target(username.name(), Message.TargetType.PLAYER)
                            .build().send(b, executor));
                });
                return;
            }

            throw new TeleportationException(TeleportationException.Type.TARGET_NOT_FOUND, plugin);
        }

        fireEvent((event) -> {
            final Position target = (Position) this.target;
            final boolean local = !plugin.getSettings().getCrossServer().isEnabled()
                    || target.getServer().equals(plugin.getServerName());
            if (type == Type.GUILD && local) {
                plugin.guildLanding(teleporter.getUuid(), target).whenComplete((allowed, error) -> {
                    if (error != null || !Boolean.TRUE.equals(allowed)) {
                        plugin.runSync(() -> teleporter.getAudience().sendMessage(
                                net.kyori.adventure.text.Component.text("公会领地或传送权限已变化，传送取消")), teleporter);
                        return;
                    }
                    plugin.runAsync(() -> runTeleportCallback(() -> {
                        if (teleporter.isValid()) completePositionTeleport(teleporter, target, true);
                    }));
                });
            } else if (type == Type.RANDOM_TELEPORT && local) {
                // Claims can change during warmup or a proxy transfer. Recheck on the destination
                // before charging; resume database/economy work away from the target region.
                plugin.isRtpLocationAllowed(target).whenComplete((allowed, error) -> {
                    if (error != null || !Boolean.TRUE.equals(allowed)) {
                        plugin.runSync(() -> plugin.getLocales().getLocale("error_rtp_randomization_timeout")
                                .ifPresent(teleporter::sendMessage), teleporter);
                        return;
                    }
                    plugin.runAsync(() -> runTeleportCallback(() -> {
                        if (teleporter.isValid()) {
                            completePositionTeleport(teleporter, target, true);
                        }
                    }));
                });
            } else {
                completePositionTeleport(teleporter, target, local);
            }
        });
    }

    private void completePositionTeleport(OnlineUser teleporter, Position target, boolean local) {
        if (local) {
            validateLocalWorld(target);
        }
        performTransactions();
        if (updateLastPosition && canReturnToWorld(teleporter)) {
            plugin.getDatabase().setLastPosition(teleporter, teleporter.getPosition());
        }
        if (local) {
            if (type == Type.RANDOM_TELEPORT) {
                // Bukkit checks the world border here, then schedules teleportAsync on the entity.
                plugin.runSync(() -> runTeleportCallback(() -> finishLocalTeleport(teleporter, target)));
            } else {
                finishLocalTeleport(teleporter, target);
            }
            return;
        }
        plugin.getDatabase().setCurrentTeleport(teleporter, this);
        plugin.getBroker().ifPresent(b -> ((PluginMessageBroker) b).changeServer(teleporter, target.getServer()));
    }

    private void finishLocalTeleport(OnlineUser teleporter, Position target) {
        teleporter.teleportLocally(target, async);
        displayTeleportingComplete(teleporter);
        teleporter.handleInvulnerability();
    }

    private void executeRemote() throws TeleportationException {
        final Username teleporter = (Username) this.teleporter;
        if (!plugin.getSettings().getCrossServer().isEnabled()) {
            throw new TeleportationException(TeleportationException.Type.TELEPORTER_NOT_FOUND, plugin);
        }

        fireEvent((event) -> plugin.getBroker().ifPresent(b -> {
            performTransactions();
            if (target instanceof Username username) {
                Message.builder()
                        .type(Message.MessageType.TELEPORT_TO_NETWORKED_USER)
                        .target(teleporter.name(), Message.TargetType.PLAYER)
                        .payload(Payload.string(username.name()))
                        .build().send(b, executor);
                return;
            }

            Message.builder()
                    .type(Message.MessageType.TELEPORT_TO_POSITION)
                    .target(teleporter.name(), Message.TargetType.PLAYER)
                    .payload(Payload.position((Position) target))
                    .build().send(b, executor);
        }));
    }

    private boolean canReturnToWorld(@NotNull OnlineUser user) {
        return plugin.getSettings().getGeneral().getBackCommand().canReturnToWorld(user.getPosition().getWorld());
    }

    @NotNull
    private Optional<OnlineUser> resolveLocalTeleporter() throws TeleportationException {
        if (this.teleporter instanceof Username username) {
            return username.findLocally(plugin);
        }
        return Optional.of((OnlineUser) this.teleporter);
    }

    public void displayTeleportingComplete(@NotNull OnlineUser teleporter) {
        plugin.getLocales().getLocale("teleporting_complete")
                .ifPresent(teleporter::sendMessage);
        plugin.getSettings().getGeneral().getSoundEffects().get(Settings.SoundEffectAction.TELEPORTATION_COMPLETE)
                .ifPresent(teleporter::playSound);
    }

    // Fire the teleport event
    private void fireEvent(@NotNull Consumer<ITeleportEvent> afterFired) {
        plugin.fireEvent(plugin.getTeleportEvent(this), event -> runTeleportCallback(() -> afterFired.accept(event)));
    }

    private void validateLocalWorld(@NotNull Position destination) {
        if (!plugin.isWorldLoaded(destination.getWorld())) {
            final World world = destination.getWorld();
            plugin.log(Level.WARNING, "Cannot teleport " + teleporter.getName() + " on server '"
                    + plugin.getServerName() + "': destination world '" + world.getName()
                    + "' (" + world.getUuid() + ") is not loaded locally; destination server is '"
                    + destination.getServer() + "'. Check the destination's world and server settings.");
            throw new TeleportationException(TeleportationException.Type.WORLD_NOT_FOUND, plugin);
        }
    }

    // Event callbacks and RTP continuations run after the command's exception handler has returned.
    private void runTeleportCallback(@NotNull Runnable callback) {
        try {
            callback.run();
        } catch (TeleportationException exception) {
            plugin.runSync(() -> exception.displayMessage(executor, teleporter.getName()), executor);
        }
    }

    // Check economy actions
    protected void validateTransactions() throws TeleportationException {
        if (actions.stream()
                .map(action -> plugin.validateTransaction(executor, action, transactionWorld))
                .anyMatch(result -> !result)) {
            throw new TeleportationException(TeleportationException.Type.TRANSACTION_FAILED, plugin);
        }
    }

    // Perform economy and cooldown transactions
    private void performTransactions() {
        actions.forEach(action -> plugin.performTransaction(executor, action, transactionWorld));
    }

    /**
     * Represents the type of teleport being used.
     */
    @Getter
    @AllArgsConstructor
    public enum Type {
        TELEPORT(0),
        RESPAWN(1),
        BACK(2),
        RANDOM_TELEPORT(3),
        GUILD(4);

        private final int typeId;

        /**
         * Returns a {@link Type} by its type id.
         *
         * @param typeId The type id of the {@link Type} to return.
         * @return The {@link Type} of the given type id.
         */
        public static Optional<Type> getTeleportType(int typeId) {
            return Arrays.stream(values())
                    .filter(type -> type.getTypeId() == typeId)
                    .findFirst();
        }

    }
}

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

package net.william278.huskhomes.util;

import net.william278.huskhomes.BukkitHuskHomes;
import net.william278.huskhomes.hook.DominionHook;
import net.william278.huskhomes.position.Location;
import net.william278.huskhomes.random.RtpSearch;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.World;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;

public interface BukkitSavePositionProvider extends SavePositionProvider {

    @Override
    default CompletableFuture<Boolean> isRtpLocationAllowed(@NotNull Location location) {
        final BukkitHuskHomes plugin = (BukkitHuskHomes) getPlugin();
        if (plugin.isStopping()) {
            return CompletableFuture.completedFuture(false);
        }
        if (!plugin.getSettings().getRtp().isAvoidDominion() || !plugin.isDependencyAvailable("Dominion")) {
            return CompletableFuture.completedFuture(true);
        }
        // An installed but unavailable integration must not silently approve protected points.
        return plugin.getHook(DominionHook.class).map(hook -> hook.isRtpAllowed(location))
                .orElseGet(() -> CompletableFuture.completedFuture(false));
    }

    @Override
    default CompletableFuture<Optional<Location>> findSafeGroundLocation(@NotNull Location location) {
        return findSafeGroundLocation(location, null);
    }

    @Override
    default CompletableFuture<Optional<Location>> findSafeGroundLocation(@NotNull Location location,
                                                                        @Nullable RtpSearch search) {
        final BukkitHuskHomes plugin = (BukkitHuskHomes) getPlugin();
        if (plugin.isStopping() || (search != null && !search.active())) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        // Install the continuation before dispatch so even a fast scheduler runs it on the global region.
        final CompletableFuture<Void> ready = new CompletableFuture<>();
        final CompletableFuture<Optional<Location>> result = ready.thenCompose(ignored -> {
            if (plugin.isStopping() || (search != null && !search.active())) {
                return CompletableFuture.completedFuture(Optional.empty());
            }
            final org.bukkit.Location target = BukkitHuskHomes.Adapter.adapt(location);
            final World world = target.getWorld();
            if (world == null || (search != null && search.isRefill() && !world.getUID().equals(location.getWorld().getUuid()))
                    || !world.getWorldBorder().isInside(target)) {
                return CompletableFuture.completedFuture(Optional.empty());
            }
            final int minY = getMinHeight(world);
            final int maxY = getMaxHeight(world);
            if ((long) maxY - minY < 3) return CompletableFuture.completedFuture(Optional.empty());
            return plugin.getChunkSnapshot(target, search).thenApplyAsync(snapshot -> {
                if (plugin.isStopping() || (search != null && !search.active())) return Optional.empty();
                if (search != null) search.stage("terrain");
                return findSafeLocationNear(location, snapshot, minY, maxY);
            }, plugin::runAsync);
        });
        final Task.Sync task = plugin.getSyncTask(() -> ready.complete(null), null, 1L);
        if (search != null) search.cancelPending(ready, () -> {
            if (ready.cancel(false)) task.cancel();
        });
        try {
            task.run();
        } catch (RuntimeException error) {
            task.cancel();
            ready.completeExceptionally(error);
        }
        return result;
    }

    /**
     * Search for a safe ground location near the given location.
     *
     * @param location The location to search around
     * @param chunk    The chunk snapshot to search
     * @param minY     The minimum Y value of the world
     * @param maxY     The maximum Y value of the world
     * @return An optional safe location, within 4 blocks of the given location
     */
    private Optional<Location> findSafeLocationNear(@NotNull Location location, @NotNull ChunkSnapshot chunk,
                                                    int minY, int maxY) {
        final int chunkX = ((int) Math.floor(location.getX())) & 0xF;
        final int chunkZ = ((int) Math.floor(location.getZ())) & 0xF;

        for (int dx = -SEARCH_RADIUS; dx <= SEARCH_RADIUS; dx++) {
            for (int dz = -SEARCH_RADIUS; dz <= SEARCH_RADIUS; dz++) {
                final int x = chunkX + dx;
                final int z = chunkZ + dz;
                if (x < 0 || x >= 16 || z < 0 || z >= 16) {
                    continue;
                }

                final Optional<Integer> y = getY(location, chunk, minY, maxY, x, z);
                if (y.isPresent()) {
                    double locx = Math.floor(location.getX()) + dx + 0.5d;
                    double locz = Math.floor(location.getZ()) + dz + 0.5d;
                    return Optional.of(Location.at(
                            locx,
                            y.get(),
                            locz,
                            location.getWorld()
                    ));
                }
            }
        }
        return Optional.empty();
    }

    private boolean isSafeLocation(@NotNull ChunkSnapshot chunk, int x, int y, int z) {
        final Material blockType = chunk.getBlockType(x, y - 1, z);
        final Material bodyBlockType = chunk.getBlockType(x, y, z);
        final Material headBlockType = chunk.getBlockType(x, y + 1, z);

        return isBlockSafeForStanding(blockType.getKey().toString())
                && isBlockSafeForOccupation(bodyBlockType.getKey().toString())
                && isBlockSafeForOccupation(headBlockType.getKey().toString());
    }

    private Optional<Integer> getY(@NotNull Location location, @NotNull ChunkSnapshot chunk, int minY, int maxY, int x, int z) {
        if (location.getWorld().getEnvironment().equals(net.william278.huskhomes.position.World.Environment.NETHER)) {
            for (int y = minY + 1; y < Math.min(chunk.getHighestBlockYAt(x, z), maxY - 1); y++) {
                if (isSafeLocation(chunk, x, y, z)) {
                    return Optional.of(y);
                }
            }
            return Optional.empty();
        } else {
            final int y = Math.max(minY + 1, chunk.getHighestBlockYAt(x, z)) + 1;
            return y < maxY - 1 && isSafeLocation(chunk, x, y, z) ? Optional.of(y) : Optional.empty();
        }
    }

    private int getMinHeight(World world) {
        int minHeight = world.getMinHeight();
        for (String pair : getPlugin().getSettings().getRtp().getMinHeight()) {
            String worldName = pair.split(":")[0];
            int settingsHeight = Integer.parseInt(pair.split(":")[1]);
            if (world.getName().equals(worldName) && settingsHeight >= minHeight) {
                minHeight = settingsHeight;
            }
        }
        return minHeight;
    }

    private int getMaxHeight(World world) {
        int maxHeight = world.getMaxHeight();
        for (String pair : getPlugin().getSettings().getRtp().getMaxHeight()) {
            String worldName = pair.split(":")[0];
            int settingsHeight = Integer.parseInt(pair.split(":")[1]);
            if (world.getName().equals(worldName) && settingsHeight <= maxHeight) {
                maxHeight = settingsHeight;
            }
        }
        return maxHeight;
    }

    

}

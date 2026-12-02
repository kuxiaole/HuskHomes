/* SPDX-License-Identifier: Apache-2.0 */
package net.william278.huskhomes.database;

import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Shared menu metadata. All methods perform IO and must be called off player/region threads. */
public final class MenuDataStore {
    public static final int MAX_ICON_LENGTH = 48_000;
    private static final String ICONS = "`%saved_position_data%_menu_icons`";
    private static final String SERVERS = "`%meta_data%_menu_servers`";
    private final Database database;

    MenuDataStore(Database database) { this.database = database; }

    public void initialize() {
        execute(connection -> {
            try (var statement = connection.createStatement()) {
                statement.execute(sql("CREATE TABLE IF NOT EXISTS " + ICONS + " ("
                        + "`saved_position_id` INTEGER NOT NULL PRIMARY KEY, `icon` TEXT NOT NULL, "
                        + "FOREIGN KEY (`saved_position_id`) REFERENCES `%saved_position_data%` (`id`) ON DELETE CASCADE)"
                        + (mysql() ? " ENGINE=InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci" : "")));
                statement.execute(sql("CREATE TABLE IF NOT EXISTS " + SERVERS + " ("
                        + "`server_id` VARCHAR(255) NOT NULL PRIMARY KEY, `alias` VARCHAR(128) NOT NULL)"
                        + (mysql() ? " ENGINE=InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci" : "")));
            }
            return null;
        });
    }

    public Map<String, String> getServerAliases() {
        return execute(connection -> {
            final Map<String, String> result = new HashMap<>();
            try (var statement = connection.prepareStatement(sql("SELECT `server_id`, `alias` FROM " + SERVERS));
                 var rows = statement.executeQuery()) {
                while (rows.next()) result.put(rows.getString(1), rows.getString(2));
            }
            return Map.copyOf(result);
        });
    }

    /** Each server publishes only its own display name. An empty alias removes that publication. */
    public void setServerAlias(String server, String alias) {
        if (server.length() > 255 || alias.length() > 128) throw new IllegalArgumentException("Server alias is too long");
        execute(connection -> {
            final String query = alias.isBlank() ? "DELETE FROM " + SERVERS + " WHERE `server_id`=?"
                    : upsert(SERVERS, "server_id", "alias", "VALUES (?, ?)");
            try (var statement = connection.prepareStatement(sql(query))) {
                statement.setString(1, server.toLowerCase(Locale.ROOT));
                if (!alias.isBlank()) statement.setString(2, alias);
                statement.executeUpdate();
            }
            return null;
        });
    }

    public Map<UUID, String> getHomeIcons(UUID owner) {
        return getHomeIcons(owner, null);
    }

    /** Passing the visible home IDs bounds icon IO to the current page. Null selects all of the owner's icons. */
    public Map<UUID, String> getHomeIcons(UUID owner, List<UUID> homes) {
        if (homes != null && homes.isEmpty()) return Map.of();
        return execute(connection -> {
            final Map<UUID, String> result = new HashMap<>();
            try (var statement = connection.prepareStatement(sql("SELECT h.`uuid`, i.`icon` FROM " + ICONS
                    + " i JOIN `%home_data%` h ON i.`saved_position_id`=h.`saved_position_id` WHERE h.`owner_uuid`=?"
                    + (homes == null ? "" : " AND h.`uuid` IN (" + String.join(",", java.util.Collections.nCopies(homes.size(), "?")) + ")")))) {
                statement.setString(1, owner.toString());
                if (homes != null) for (int i = 0; i < homes.size(); i++) statement.setString(i + 2, homes.get(i).toString());
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) {
                        final String icon = rows.getString(2);
                        if (icon != null && icon.length() <= MAX_ICON_LENGTH) result.put(UUID.fromString(rows.getString(1)), icon);
                    }
                }
            }
            return Map.copyOf(result);
        });
    }

    /** Ownership is checked in the same statement as the write, including when resetting an icon. */
    public boolean setHomeIcon(UUID owner, UUID home, String icon) {
        if (icon != null && icon.length() > MAX_ICON_LENGTH) throw new IllegalArgumentException("Home icon is too large");
        return execute(connection -> {
            final String select = "SELECT `saved_position_id`" + (icon == null ? "" : ", ?")
                    + " FROM `%home_data%` WHERE `uuid`=? AND `owner_uuid`=?";
            final String query = icon == null ? "DELETE FROM " + ICONS + " WHERE `saved_position_id` IN (" + select + ")"
                    : upsert(ICONS, "saved_position_id", "icon", select);
            try (var statement = connection.prepareStatement(sql(query))) {
                int index = 1;
                if (icon != null) statement.setString(index++, icon);
                statement.setString(index++, home.toString());
                statement.setString(index, owner.toString());
                return statement.executeUpdate() > 0;
            }
        });
    }

    private boolean mysql() {
        return database.plugin.getSettings().getDatabase().getType() == Database.Type.MYSQL
                || database.plugin.getSettings().getDatabase().getType() == Database.Type.MARIADB;
    }

    private String upsert(String table, String key, String value, String source) {
        final String columns = " (`" + key + "`, `" + value + "`) ";
        if (database.plugin.getSettings().getDatabase().getType() == Database.Type.H2) {
            return "MERGE INTO " + table + columns + "KEY (`" + key + "`) " + source;
        }
        return "INSERT INTO " + table + columns + source + (mysql()
                ? " ON DUPLICATE KEY UPDATE `" + value + "`=VALUES(`" + value + "`)"
                : " ON CONFLICT (`" + key + "`) DO UPDATE SET `" + value + "`=excluded.`" + value + "`");
    }

    private String sql(String query) {
        return database.format(database.plugin.getSettings().getDatabase().getType() == Database.Type.POSTGRESQL
                ? query.replace('`', '"') : query);
    }

    private <T> T execute(Database.SqlOperation<T> operation) {
        try { return database.withMenuConnection(operation); }
        catch (SQLException error) { throw new IllegalStateException("Failed to access HuskHomes menu storage", error); }
    }
}

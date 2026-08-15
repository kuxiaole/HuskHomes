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

package net.william278.huskhomes.config;

import com.google.common.collect.Maps;
import de.exlll.configlib.Configuration;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import net.kyori.adventure.text.Component;
import net.william278.huskhomes.util.ListOptions;
import org.apache.commons.text.StringEscapeUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.TestOnly;

import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;

/**
 * Loaded locales used by the plugin to display styled messages.
 */
@SuppressWarnings("FieldMayBeFinal")
@Configuration
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class Locales {

    static final String CONFIG_HEADER = """
            ┏━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━┓
            ┃      HuskHomes Locales       ┃
            ┃    Developed by William278   ┃
            ┣━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━┛
            ┣╸ See plugin about menu for international locale credits
            ┣╸ Formatted in MiniMessage: https://docs.papermc.io/adventure/minimessage/
            ┗╸ Translate HuskHomes: https://william278.net/docs/huskhomes/translations""";

    protected static final String DEFAULT_LOCALE = "en-gb";

    private static final MiniMessageBridge MINI_MESSAGE = MiniMessageBridge.create();

    // The raw set of locales loaded from yaml
    private Map<String, String> locales = Maps.newTreeMap();

    static boolean isMineDownFormatted(@NotNull String content) {
        return content.contains("Formatted in MineDown");
    }

    @TestOnly
    @NotNull
    public Map<String, String> getRawLocales() {
        return locales;
    }

    /**
     * Add missing locale entries from a bundled/default locale set.
     *
     * @param defaults the default locales to read missing entries from
     * @return the number of entries added
     */
    public int addMissingLocales(@NotNull Locales defaults) {
        int added = 0;
        for (Map.Entry<String, String> entry : defaults.locales.entrySet()) {
            if (!locales.containsKey(entry.getKey())) {
                locales.put(entry.getKey(), entry.getValue());
                added++;
            }
        }
        return added;
    }

    /**
     * Returns a raw, unformatted locale loaded from the locales file.
     *
     * @param localeId String identifier of the locale, corresponding to a key in the file
     * @return An {@link Optional} containing the locale corresponding to the id, if it exists
     */
    public Optional<String> getRawLocale(@NotNull String localeId) {
        return Optional.ofNullable(locales.get(localeId)).map(StringEscapeUtils::unescapeJava);
    }

    /**
     * Returns a raw, un-formatted locale loaded from the locales file, with replacements applied.
     *
     * <p>Note that replacements will not be MiniMessage-escaped; use {@link #escapeText(String)} to escape replacements
     *
     * @param localeId     String identifier of the locale, corresponding to a key in the file
     * @param replacements Ordered array of replacement strings to fill in placeholders with
     * @return An {@link Optional} containing the replacement-applied locale corresponding to the id, if it exists
     */
    public Optional<String> getRawLocale(@NotNull String localeId, @NotNull String... replacements) {
        return getRawLocale(localeId).map(locale -> applyReplacements(locale, replacements));
    }

    /**
     * Returns a MiniMessage-formatted locale from the locales file.
     *
     * @param localeId String identifier of the locale, corresponding to a key in the file
     * @return An {@link Optional} containing the formatted locale corresponding to the id, if it exists
     */
    public Optional<Component> getLocale(@NotNull String localeId) {
        return getRawLocale(localeId).map(this::format);
    }

    /**
     * Returns a MiniMessage-formatted locale from the locales file, with replacements applied.
     *
     * <p>Note that replacements will be MiniMessage-escaped before application
     *
     * @param localeId     String identifier of the locale, corresponding to a key in the file
     * @param replacements Ordered array of replacement strings to fill in placeholders with
     * @return An {@link Optional} containing the replacement-applied, formatted locale corresponding to the id
     */
    public Optional<Component> getLocale(@NotNull String localeId, @NotNull String... replacements) {
        return getRawLocale(localeId, Arrays.stream(replacements).map(Locales::escapeText)
                .toArray(String[]::new)).map(this::format);
    }

    /**
     * Returns a MiniMessage-formatted component.
     *
     * @param text The MiniMessage text to format
     * @return A {@link Component} containing the formatted text
     */
    @NotNull
    public Component format(@NotNull String text) {
        return formatText(text);
    }

    /**
     * Returns a MiniMessage-formatted component.
     *
     * @param text The MiniMessage text to format
     * @return A {@link Component} containing the formatted text
     */
    @NotNull
    public static Component formatText(@NotNull String text) {
        return MINI_MESSAGE.deserialize(text);
    }

    /**
     * Apply placeholder replacements to a raw locale.
     *
     * @param rawLocale    The raw, unparsed locale
     * @param replacements Ordered array of replacement strings to fill in placeholders with
     * @return the raw locale, with inserted placeholders
     */
    @NotNull
    private String applyReplacements(@NotNull String rawLocale, @NotNull String... replacements) {
        int replacementIndexer = 1;
        for (String replacement : replacements) {
            String replacementString = "%" + replacementIndexer + "%";
            rawLocale = rawLocale.replace(replacementString, replacement);
            replacementIndexer += 1;
        }
        return rawLocale;
    }

    /**
     * Escape a string from MiniMessage formatting for use in a MiniMessage-formatted locale.
     *
     * @param string The string to escape
     * @return The escaped string
     */
    @NotNull
    public static String escapeText(@NotNull String string) {
        return MINI_MESSAGE.escapeTags(string);
    }

    @NotNull
    public String truncateText(@NotNull String string, int truncateAfter) {
        if (string.isBlank()) {
            return string;
        }
        return string.length() > truncateAfter ? string.substring(0, truncateAfter) + "…" : string;
    }

    @NotNull
    public String getNotApplicable() {
        return getRawLocale("not_applicable").orElse("N/A");
    }

    @NotNull
    public String getListJoiner() {
        return getRawLocale("list_separator").orElse(", ");
    }

    @NotNull
    public String getNone() {
        return getRawLocale("none").orElse("(none)");
    }

    @NotNull
    public ListOptions.Builder getBaseList(int itemsPerPage) {
        return new ListOptions.Builder()
                .setFooterFormat(getRawLocale("list_footer",
                        "%previous_page_button%", "%current_page%",
                        "%total_pages%", "%next_page_button%", "%page_jumpers%").orElse(""))
                .setNextButtonFormat(getRawLocale("list_next_page_button",
                        "%next_page_index%", "%command%").orElse(""))
                .setPreviousButtonFormat(getRawLocale("list_previous_page_button",
                        "%previous_page_index%", "%command%").orElse(""))
                .setPageJumpersFormat(getRawLocale("list_page_jumpers",
                        "%page_jump_buttons%").orElse(""))
                .setPageJumperPageFormat(getRawLocale("list_page_jumper_button",
                        "%target_page_index%", "%command%").orElse(""))
                .setPageJumperCurrentPageFormat(getRawLocale("list_page_jumper_current_page",
                        "%current_page%").orElse(""))
                .setPageJumperPageSeparator(getRawLocale("list_page_jumper_separator").orElse(""))
                .setPageJumperGroupSeparator(getRawLocale("list_page_jumper_group_separator").orElse(""))
                .setItemSeparator(getRawLocale("list_item_divider").orElse(" "))
                .setEscapeItems(false)
                .setSpaceAfterHeader(false)
                .setSpaceBeforeFooter(false)
                .setItemsPerPage(itemsPerPage);
    }

    /**
     * Represents where a locale should be displayed.
     */
    public enum DisplaySlot {
        CHAT,
        ACTION_BAR,
        SUBTITLE,
        TITLE,
        NONE
    }

    private record MiniMessageBridge(@NotNull Object miniMessage, @NotNull Method deserialize,
                                     @NotNull Object emptyResolvers, @NotNull Method escapeTags) {

        @NotNull
        private static MiniMessageBridge create() {
            return create(nativeAdventureRoot()).or(() -> create(shadedAdventureRoot()))
                    .orElseThrow(() -> new IllegalStateException("Failed to find a MiniMessage implementation"));
        }

        @NotNull
        private static Optional<MiniMessageBridge> create(@NotNull String adventureRoot) {
            try {
                final ClassLoader loader = Locales.class.getClassLoader();
                final Class<?> miniMessageType = Class.forName(
                        adventureRoot + ".text.minimessage.MiniMessage", true, loader
                );
                final Class<?> tagResolverType = Class.forName(
                        adventureRoot + ".text.minimessage.tag.resolver.TagResolver", true, loader
                );
                final Object miniMessage = miniMessageType.getMethod("miniMessage").invoke(null);
                final Object emptyResolvers = Array.newInstance(tagResolverType, 0);
                return Optional.of(new MiniMessageBridge(
                        miniMessage,
                        miniMessageType.getMethod("deserialize", String.class, emptyResolvers.getClass()),
                        emptyResolvers,
                        miniMessageType.getMethod("escapeTags", String.class)
                ));
            } catch (ReflectiveOperationException | LinkageError e) {
                return Optional.empty();
            }
        }

        @NotNull
        private Component deserialize(@NotNull String text) {
            try {
                return (Component) deserialize.invoke(miniMessage, text, emptyResolvers);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("Failed to parse MiniMessage text", e);
            } catch (InvocationTargetException e) {
                throw rethrow("Failed to parse MiniMessage text", e);
            }
        }

        @NotNull
        private String escapeTags(@NotNull String text) {
            try {
                return (String) escapeTags.invoke(miniMessage, text);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("Failed to escape MiniMessage text", e);
            } catch (InvocationTargetException e) {
                throw rethrow("Failed to escape MiniMessage text", e);
            }
        }

        @NotNull
        private static RuntimeException rethrow(@NotNull String message, @NotNull InvocationTargetException e) {
            final Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                return runtimeException;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            return new IllegalStateException(message, cause);
        }

        @NotNull
        private static String nativeAdventureRoot() {
            return String.join(".", "net", "kyori", "adventure");
        }

        @NotNull
        private static String shadedAdventureRoot() {
            return String.join(".", "net", "william278", "huskhomes", "libraries", "adventure");
        }

    }

}

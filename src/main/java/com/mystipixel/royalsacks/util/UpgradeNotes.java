package com.mystipixel.royalsacks.util;

import com.mystipixel.royalsacks.sack.SackRegistry;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Startup notes for servers whose sacks/ and menus.yml were written by an older version: the plugin never
 * rewrites those files, so items and buttons added in later versions only appear once the admin adds them.
 * This only logs; nothing is changed.
 */
public final class UpgradeNotes {

    private static final java.util.Map<String, List<String>> BUTTONS = java.util.Map.of(
            "main", List.of("insert", "sell", "previous-page", "next-page"),
            "sack", List.of("insert", "sell", "pickup-on", "pickup-off"));

    private UpgradeNotes() {
    }

    /** Items the jar's own sack files list that no sack on this server holds. */
    public static List<String> missingItems(Collection<YamlConfiguration> bundledSacks, Collection<String> serverItems) {
        Set<String> have = new HashSet<>();
        serverItems.forEach(id -> have.add(SackRegistry.normalize(id)));
        List<String> missing = new ArrayList<>();
        for (YamlConfiguration sack : bundledSacks) {
            for (String id : sack.getStringList("items")) {
                String key = SackRegistry.normalize(id);
                if (!have.contains(key) && !missing.contains(key)) {
                    missing.add(key);
                }
            }
        }
        return missing;
    }

    /** Buttons ("main.insert", "sack.sell", ...) the jar's menus.yml has and the server's own file lacks. */
    public static List<String> missingButtons(YamlConfiguration bundled, YamlConfiguration server) {
        List<String> missing = new ArrayList<>();
        for (String menu : List.of("main", "sack")) {
            ConfigurationSection own = server.getConfigurationSection(menu);
            for (String button : BUTTONS.get(menu)) {
                String path = menu + "." + button;
                // isSet ignores the jar's defaults, so this sees only what the server's file says
                if (bundled.isConfigurationSection(path) && (own == null || !own.isSet(button))) {
                    missing.add(path);
                }
            }
        }
        return missing;
    }

    public static void log(List<String> items, List<String> buttons, Consumer<String> info) {
        if (!items.isEmpty()) {
            info.accept(items.size() + " item(s) in this version's default sacks are in none of your sack files: "
                    + String.join(", ", items) + ". Add any you want to a file in sacks/ (the defaults are in the jar's"
                    + " sacks/ folder); existing files are never rewritten.");
        }
        if (!buttons.isEmpty()) {
            info.accept("Your menus.yml has no " + String.join(", ", buttons) + " button(s), so they don't show."
                    + " Copy them from the jar's menus.yml, or delete menus.yml to get the new default.");
        }
    }
}

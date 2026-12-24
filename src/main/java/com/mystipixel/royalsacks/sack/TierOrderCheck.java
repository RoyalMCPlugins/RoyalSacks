package com.mystipixel.royalsacks.sack;

import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Players' sizes are stored by position (their n-th size), so a size inserted, removed or reordered in a
 * sack file silently moves everyone who bought one after it. This remembers each sack's size capacities and
 * warns on load when a change is anything other than sizes added at the end.
 */
public final class TierOrderCheck {

    private TierOrderCheck() {
    }

    public static void check(SackRegistry registry, File file, Consumer<String> warn) {
        YamlConfiguration seen = YamlConfiguration.loadConfiguration(file);
        boolean changed = false;
        for (SackDefinition sack : registry.all()) {
            List<Long> now = capacities(sack);
            List<Long> before = seen.getLongList(sack.id());
            if (!before.equals(now)) {
                String problem = problem(before, now);
                if (problem != null) {
                    // repeated on every load until the admin acts, so it isn't missed in one startup log
                    warn.accept("Sack '" + sack.id() + "': " + problem + " Sizes are stored by position, so players who"
                            + " bought a size after that point now have a different one. Add new sizes at the end only."
                            + " Put the sizes back, or delete " + file.getName() + " to accept the new order.");
                    continue;
                }
                seen.set(sack.id(), now);
                changed = true;
            }
        }
        if (changed) {
            try {
                file.getParentFile().mkdirs();
                seen.save(file);
            } catch (IOException e) {
                warn.accept("Could not save " + file.getName() + ": " + e.getMessage());
            }
        }
    }

    /** What changed in a way that moves bought sizes, or null when sizes were only added at the end. */
    static String problem(List<Long> before, List<Long> now) {
        if (before.isEmpty()) {
            return null;
        }
        if (now.size() < before.size()) {
            return "it had " + before.size() + " sizes and now has " + now.size() + ".";
        }
        for (int i = 0; i < before.size(); i++) {
            if (!before.get(i).equals(now.get(i))) {
                return "size " + (i + 1) + " held " + before.get(i) + " and now holds " + now.get(i) + ".";
            }
        }
        return null;
    }

    private static List<Long> capacities(SackDefinition sack) {
        List<Long> out = new ArrayList<>();
        sack.tiers().forEach(t -> out.add(t.capacity()));
        return out;
    }
}

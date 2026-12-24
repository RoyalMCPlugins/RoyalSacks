package com.mystipixel.royalsacks.gui;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

/** Lets one press per player through, then ignores that player's presses until the cooldown has passed. Main thread. */
final class ClickCooldown {

    private final long millis;
    private final LongSupplier clock;
    private final Map<UUID, Long> last = new HashMap<>();

    ClickCooldown(long millis, LongSupplier clock) {
        this.millis = millis;
        this.clock = clock;
    }

    boolean tryAcquire(UUID player) {
        long now = clock.getAsLong();
        Long before = last.get(player);
        if (before != null && now - before < millis) {
            return false;
        }
        last.put(player, now);
        // keep the map small: entries past their cooldown mean nothing
        if (last.size() > 256) {
            last.values().removeIf(at -> now - at >= millis);
        }
        return true;
    }
}

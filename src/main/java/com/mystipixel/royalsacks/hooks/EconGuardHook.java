package com.mystipixel.royalsacks.hooks;

import com.mystipixel.royalcommon.hooks.EconGuardReporter;
import org.bukkit.entity.Player;

import java.util.logging.Logger;

/**
 * Tells EconGuard about the coins paid for bigger sacks. Does nothing without EconGuard, and never throws.
 * Each report carries the RoyalSkyblock profile the coins were on, or none when sacks are per player; an older
 * EconGuard gets them without. Sales are not reported here: RoyalBazaar makes and reports them, and a second report would count them twice.
 */
public final class EconGuardHook {

    private static final String SOURCE = "sacks";

    private final EconGuardReporter guard;

    public EconGuardHook(Logger logger) {
        this.guard = new EconGuardReporter(logger);
    }

    public boolean isPresent() {
        return guard.isPresent();
    }

    /** Coins taken for a bigger sack. */
    public void upgradePaid(Player player, String profile, String sackId, double coins) {
        guard.record(player.getUniqueId(), player.getName(), SOURCE, "upgrade", coins, false, Double.NaN,
                null, null, sackId, null, profile, null);
    }

    /** Those coins given back because the upgrade failed. */
    public void upgradeRefunded(Player player, String profile, String sackId, double coins) {
        guard.record(player.getUniqueId(), player.getName(), SOURCE, "upgrade-refund", coins, true, Double.NaN,
                null, null, sackId, null, profile, null);
    }
}

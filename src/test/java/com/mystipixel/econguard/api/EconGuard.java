package com.mystipixel.econguard.api;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Stands in for the real EconGuard bridge, which RoyalSacks finds by this name. */
public final class EconGuard {

    public static final List<String> ROWS = new ArrayList<>();

    private EconGuard() {
    }

    public static void record(UUID player, String playerName, String source, String action, double amount,
                              boolean incoming, double balanceAfter, UUID counterparty, String counterpartyName,
                              String item, String note) {
        ROWS.add(playerName + " " + source + "/" + action + " " + amount + (incoming ? " in " : " out ") + item);
    }
}

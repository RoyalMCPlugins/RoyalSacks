package com.mystipixel.royalsacks.hooks;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * Asks RoyalSkyblock to save a player's profile now, after items moved between a sack and their inventory,
 * so a crash can't roll the inventory back behind the sack. Without RoyalSkyblock the server's own player
 * file is saved instead. Main thread.
 */
public final class SkyblockSave {

    private final Method savePlayerNow;

    public SkyblockSave() {
        Method found = null;
        try {
            found = Class.forName("com.mystipixel.royalskyblock.api.RoyalSkyblockApi")
                    .getMethod("savePlayerNow", UUID.class);
        } catch (ReflectiveOperationException | LinkageError notInstalled) {
            // RoyalSkyblock absent or too old
        }
        this.savePlayerNow = found;
    }

    public void save(UUID player) {
        if (savePlayerNow != null && Bukkit.getPluginManager().isPluginEnabled("RoyalSkyblock")) {
            try {
                savePlayerNow.invoke(null, player);
                return;
            } catch (ReflectiveOperationException e) {
                // RoyalSkyblock disabled since startup: save the player file below
            }
        }
        Player online = Bukkit.getPlayer(player);
        if (online != null) {
            online.saveData();
        }
    }
}

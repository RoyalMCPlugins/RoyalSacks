package com.mystipixel.royalsacks.hooks;

import com.mystipixel.royalsacks.sack.SackService;
import com.willfp.eco.core.events.DropQueuePushEvent;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * Drops that eco pushes straight into the inventory (Telekinesis and the like) never touch the ground, so no
 * pickup event fires for them. This stores what a sack holds and hands eco back the rest. Registered only
 * when eco is enabled. HIGHEST, after drop multipliers and anything else that changes or cancels the drops.
 */
public final class TelekinesisListener implements Listener {

    private final SackService service;

    public TelekinesisListener(SackService service) {
        this.service = service;
    }

    // HIGHEST: stored items are gone from the push, so nothing may cancel it after this
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPush(DropQueuePushEvent event) {
        if (!event.isTelekinetic()) {
            // dropped on the ground: the pickup listener takes it from there
            return;
        }
        Player player = event.getPlayer();
        if (player.getGameMode() == GameMode.SPECTATOR || !player.getCanPickupItems()
                || !player.hasPermission("royalsacks.use")) {
            return;
        }
        List<ItemStack> rest = new ArrayList<>();
        boolean changed = false;
        for (ItemStack item : event.getItems()) {
            if (item == null || item.isEmpty()) {
                continue;
            }
            String itemId = service.matcher().idOf(item);
            int stored = itemId == null ? 0 : Math.min(item.getAmount(), service.pickup(player, itemId, item.getAmount()));
            if (stored <= 0) {
                rest.add(item);
                continue;
            }
            changed = true;
            if (stored < item.getAmount()) {
                ItemStack left = item.clone();
                left.setAmount(item.getAmount() - stored);
                rest.add(left);
            }
        }
        if (changed) {
            event.setItems(rest);
        }
    }
}

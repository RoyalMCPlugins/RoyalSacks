package com.mystipixel.royalsacks.sack;

import org.bukkit.event.player.PlayerAttemptPickupItemEvent;
import org.bukkit.GameMode;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;

import java.util.UUID;

/**
 * Sends picked-up items to sacks, and loads and saves a player's sacks as they join and leave.
 *
 * <p>Paper fires {@link EntityPickupItemEvent} only when some of the stack fits the inventory, and by then it has
 * shrunk the ground stack to the part that fits ({@link EntityPickupItemEvent#getRemaining()} holds the rest). So
 * the whole stack is {@code amount + remaining}, and once the entity is replaced or removed here, Paper's own
 * restore of the remainder reaches nothing: this listener must put the whole remainder back itself.
 *
 * <p>When nothing fits, only {@link PlayerAttemptPickupItemEvent} fires. Then this listener fires its own
 * {@link EntityPickupItemEvent} for the stack, so protection plugins (RoyalSkyblock's visitor rule, WorldGuard...)
 * get the same say as for a normal pickup, and stores the stack from that event.
 */
public final class PickupListener implements Listener {

    private final SackService service;
    // the event this listener fired for a full inventory, while it is being called
    private EntityPickupItemEvent probe;

    public PickupListener(SackService service) {
        this.service = service;
    }

    // HIGHEST, after protection and anything else that may cancel the pickup; a cancelled one is never stored
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        boolean probing = event == probe;
        if (!(event.getEntity() instanceof Player player) || !mayStore(player, event.getItem())) {
            if (probing) {
                event.setCancelled(true);
            }
            return;
        }
        Item entity = event.getItem();
        ItemStack stack = entity.getItemStack();
        String itemId = service.matcher().idOf(stack);
        if (itemId == null) {
            if (probing) {
                event.setCancelled(true);
            }
            return;
        }
        int total = stack.getAmount() + Math.max(0, event.getRemaining());
        int stored = Math.min(total, service.pickup(player, itemId, total));
        // the probe is always cancelled, so nothing after us treats it as an item entering the inventory
        if (probing) {
            event.setCancelled(true);
        }
        if (stored <= 0) {
            // left alone, Paper restores the full count itself
            return;
        }
        event.setCancelled(true);
        player.playPickupItemAnimation(entity, stored);
        if (stored >= total) {
            entity.remove();
        } else {
            ItemStack rest = stack.clone();
            rest.setAmount(total - stored);
            entity.setItemStack(rest);
        }
    }

    // a full inventory: Paper calls no pickup event at all, so a sack would never fill
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onAttempt(PlayerAttemptPickupItemEvent event) {
        Item entity = event.getItem();
        ItemStack stack = entity.getItemStack();
        if (probe != null || event.getRemaining() < stack.getAmount()) {
            // some of it fits: the normal pickup event follows
            return;
        }
        Player player = event.getPlayer();
        if (!mayStore(player, entity)) {
            return;
        }
        String itemId = service.matcher().idOf(stack);
        // only call other plugins when the sack would take some of it
        if (itemId == null || !service.canTake(player, itemId)) {
            return;
        }
        EntityPickupItemEvent check = new EntityPickupItemEvent(player, entity, 0);
        probe = check;
        try {
            player.getServer().getPluginManager().callEvent(check);
        } finally {
            probe = null;
        }
    }

    // what vanilla checks before an item may be picked up, and the player's own sack rights
    private boolean mayStore(Player player, Item entity) {
        if (player.getGameMode() == GameMode.SPECTATOR || !player.getCanPickupItems() || player.isDead()
                || !player.hasPermission("royalsacks.use") || entity.isDead()) {
            return false;
        }
        // an item reserved for someone else (a boss or loot drop): vanilla refuses it after the event, so must we
        UUID owner = entity.getOwner();
        return owner == null || owner.equals(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        service.join(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        service.quit(event.getPlayer());
    }
}

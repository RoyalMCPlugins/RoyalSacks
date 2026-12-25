package com.mystipixel.royalsacks.sack;

import io.papermc.paper.event.player.PlayerInventorySlotChangeEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Optional ({@code pickup.catch-given-items}): items another plugin puts straight into a player's inventory,
 * such as eco rewards that skip the drop event, go into the sacks the way picked-up items do. Anything the
 * player did themselves (clicks, drags, pickups, swaps, eating, buckets) or this plugin handed out is left
 * alone, and only while no other inventory is open. The item's sack must have auto-pickup on.
 */
public final class GivenItemsListener implements Listener {

    private record Gain(int slot, ItemStack item, int amount) {
    }

    private final Plugin plugin;
    private final SackService service;
    // the tick each player last moved items themselves (or this plugin gave them some)
    private final Map<UUID, Integer> touched = new HashMap<>();
    private final Map<UUID, List<Gain>> gains = new HashMap<>();

    // true while the player has only their own inventory open
    private final java.util.function.Predicate<Player> ownInventoryOnly;

    public GivenItemsListener(Plugin plugin, SackService service) {
        this(plugin, service, p -> p.getOpenInventory().getTopInventory().getType() == InventoryType.CRAFTING);
    }

    GivenItemsListener(Plugin plugin, SackService service, java.util.function.Predicate<Player> ownInventoryOnly) {
        this.plugin = plugin;
        this.service = service;
        this.ownInventoryOnly = ownInventoryOnly;
    }

    /** Marks the player as moving items themselves this tick. */
    public void touch(UUID player) {
        touched.put(player, plugin.getServer().getCurrentTick());
    }

    private boolean touchedRecently(UUID player) {
        Integer at = touched.get(player);
        return at != null && plugin.getServer().getCurrentTick() - at <= 1;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onSlotChange(PlayerInventorySlotChangeEvent event) {
        Player player = event.getPlayer();
        int slot = event.getSlot();
        ItemStack now = event.getNewItemStack();
        if (slot < 0 || slot >= 36 || now == null || now.isEmpty() || touchedRecently(player.getUniqueId())
                || !ownInventoryOnly.test(player)
                || !player.getItemOnCursor().isEmpty()) {
            return;
        }
        ItemStack before = event.getOldItemStack();
        int gained = now.getAmount() - (before != null && before.isSimilar(now) ? before.getAmount() : 0);
        if (gained <= 0) {
            return;
        }
        List<Gain> list = gains.computeIfAbsent(player.getUniqueId(), id -> new ArrayList<>());
        if (list.isEmpty()) {
            // a tick later, once whatever gave the items is done; a click meanwhile cancels it
            plugin.getServer().getScheduler().runTask(plugin, () -> store(player));
        }
        list.add(new Gain(slot, now.clone(), gained));
    }

    void store(Player player) {
        List<Gain> list = gains.remove(player.getUniqueId());
        if (list == null || !player.isOnline() || touchedRecently(player.getUniqueId())) {
            return;
        }
        boolean movedAny = false;
        for (Gain gain : list) {
            ItemStack current = player.getInventory().getItem(gain.slot());
            if (current == null || !current.isSimilar(gain.item())) {
                continue;
            }
            String itemId = service.matcher().idOf(current);
            if (itemId == null) {
                continue;
            }
            int take = Math.min(gain.amount(), current.getAmount());
            int stored = Math.min(take, service.pickup(player, itemId, take));
            if (stored <= 0) {
                continue;
            }
            if (stored >= current.getAmount()) {
                player.getInventory().setItem(gain.slot(), null);
            } else {
                current.setAmount(current.getAmount() - stored);
                player.getInventory().setItem(gain.slot(), current);
            }
            movedAny = true;
        }
        if (movedAny) {
            // as with pickups: the inventory is saved once the sack has it, so a crash can't bring both back
            service.saveAfterFlush(player);
        }
    }

    private void touch(Player player) {
        touch(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            touch(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            touch(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onOpen(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player) {
            touch(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(InventoryCloseEvent event) {
        // closing hands back what was in the crafting grid or on the cursor
        if (event.getPlayer() instanceof Player player) {
            touch(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player) {
            touch(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        touch(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDrop(PlayerDropItemEvent event) {
        touch(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onConsume(PlayerItemConsumeEvent event) {
        touch(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBucketFill(PlayerBucketFillEvent event) {
        touch(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        touch(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        touch(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        touch(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorld(PlayerChangedWorldEvent event) {
        touch(event.getPlayer());
    }

    // armor stands, cows and bottles hand items over through a click on the world
    @EventHandler(priority = EventPriority.MONITOR)
    public void onArmorStand(PlayerArmorStandManipulateEvent event) {
        touch(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        touch(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInteract(PlayerInteractEvent event) {
        touch(event.getPlayer());
    }

    // pick block moves a stack from the inventory into the hotbar
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPickItem(io.papermc.paper.event.player.PlayerPickItemEvent event) {
        touch(event.getPlayer());
    }

    // the recipe book puts what was in the crafting grid back into the inventory
    @EventHandler(priority = EventPriority.MONITOR)
    public void onRecipeBook(org.bukkit.event.player.PlayerRecipeBookClickEvent event) {
        touch(event.getPlayer());
    }

    // plugins that keep an inventory per game mode swap it here
    @EventHandler(priority = EventPriority.MONITOR)
    public void onGameMode(org.bukkit.event.player.PlayerGameModeChangeEvent event) {
        touch(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        touched.remove(event.getPlayer().getUniqueId());
        gains.remove(event.getPlayer().getUniqueId());
    }
}

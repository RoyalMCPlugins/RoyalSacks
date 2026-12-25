package com.mystipixel.royalsacks.gui;

import com.mystipixel.royalsacks.sack.SackService;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.plugin.Plugin;

/**
 * Every click in a sacks menu is cancelled and acted on by slot. Nothing can be moved into the menu: a sack
 * only takes items through pickup, so a click that would move items across is blocked as well.
 */
public final class SackMenuListener implements Listener {

    private final Plugin plugin;
    private final SackService service;
    private final SackMenu menu;
    private final ClickCooldown upgradeClicks = new ClickCooldown(UPGRADE_COOLDOWN_MILLIS, System::currentTimeMillis);

    static final long UPGRADE_COOLDOWN_MILLIS = 1000;

    public SackMenuListener(Plugin plugin, SackService service, SackMenu menu) {
        this.plugin = plugin;
        this.service = service;
        this.menu = menu;
    }

    // HIGHEST so no later listener un-cancels a click into the menu
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder(false) instanceof SackHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)
                || event.getClickedInventory() == null
                || !(event.getClickedInventory().getHolder(false) instanceof SackHolder)
                || event.getAction() == InventoryAction.NOTHING) {
            return;
        }
        // the profile changed under the open menu: its contents belong to the old one
        if (!holder.key().equals(service.keyFor(player))) {
            player.closeInventory();
            return;
        }
        SackHolder.Action action = holder.action(event.getSlot());
        ClickType click = event.getClick();
        // buttons answer plain and shift clicks only: a double click also sends a DOUBLE_CLICK, and number
        // keys or Q over a button aren't meant as a press
        // the drop key over an item turns auto-pickup for that item on or off
        boolean toggleItem = click == ClickType.DROP && action instanceof SackHolder.Take;
        if (action == null || !(toggleItem || click == ClickType.LEFT || click == ClickType.RIGHT
                || click == ClickType.SHIFT_LEFT || click == ClickType.SHIFT_RIGHT)) {
            return;
        }
        // the menu redraws the next size into the same slot, so a quick second click would buy that one too
        // a sale spends nothing, but a double click would start a second run against an emptied sack
        if ((action instanceof SackHolder.Upgrade || action instanceof SackHolder.Sell)
                && !upgradeClicks.tryAcquire(player.getUniqueId())) {
            return;
        }
        // next tick: opening another inventory inside a click event leaves the client out of sync
        plugin.getServer().getScheduler().runTask(plugin, () -> act(player, holder, action, click));
    }

    private void act(Player player, SackHolder holder, SackHolder.Action action, ClickType click) {
        if (player.getOpenInventory().getTopInventory().getHolder(false) != holder) {
            return;
        }
        switch (action) {
            case SackHolder.Open open -> menu.openSack(player, open.sackId(), 0);
            case SackHolder.Take take when click == ClickType.DROP -> {
                boolean on = !service.itemPickup(player, take.itemId());
                service.setItemPickup(player, take.itemId(), on);
                // said in chat too: a menus.yml from before this has no pickup line to show it
                if (plugin instanceof com.mystipixel.royalsacks.RoyalSacksPlugin sacks) {
                    sacks.messages().send(player, on ? "pickup-item-on" : "pickup-item-off",
                            java.util.Map.of("item", service.matcher().displayName(take.itemId())));
                }
                menu.refresh(player);
            }
            case SackHolder.Take take -> {
                SackService.Withdraw mode = click.isRightClick() || click.isShiftClick()
                        ? SackService.Withdraw.FILL : SackService.Withdraw.STACK;
                service.withdraw(player, take.itemId(), mode, () -> menu.refresh(player));
            }
            case SackHolder.Upgrade upgrade -> service.upgrade(player, upgrade.sackId(), () -> menu.refresh(player));
            case SackHolder.Page page -> {
                if (holder.sackId() == null) {
                    menu.openMain(player, page.page());
                } else {
                    menu.openSack(player, holder.sackId(), page.page());
                }
            }
            case SackHolder.Back back -> menu.openMain(player);
            case SackHolder.TogglePickup toggle -> {
                service.setPickup(player, !service.pickupEnabled(player));
                menu.refresh(player);
            }
            case SackHolder.ToggleSackPickup toggle -> {
                service.setSackPickup(player, toggle.sackId(), !service.sackPickup(player, toggle.sackId()));
                menu.refresh(player);
            }
            case SackHolder.Close close -> player.closeInventory();
            case SackHolder.Insert insert -> service.insert(player, insert.sackId(), () -> menu.refresh(player));
            case SackHolder.Sell sell -> service.sell(player, sell.sackId(), menu.bazaar(), () -> menu.refresh(player));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder(false) instanceof SackHolder) {
            event.setCancelled(true);
        }
    }
}

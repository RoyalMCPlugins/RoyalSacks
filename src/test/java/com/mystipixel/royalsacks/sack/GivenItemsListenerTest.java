package com.mystipixel.royalsacks.sack;

import com.mystipixel.royalsacks.item.ItemMatcher;
import io.papermc.paper.event.player.PlayerInventorySlotChangeEvent;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GivenItemsListenerTest {

    private final Plugin plugin = mock(Plugin.class);
    private final Server server = mock(Server.class);
    private final BukkitScheduler scheduler = mock(BukkitScheduler.class);
    private final SackService service = mock(SackService.class);
    private final Player player = mock(Player.class);
    private final PlayerInventory inventory = mock(PlayerInventory.class);
    private final ItemStack wheat = mock(ItemStack.class);
    private int tick = 100;
    private GivenItemsListener listener;

    @BeforeEach
    void setUp() {
        when(plugin.getServer()).thenReturn(server);
        when(server.getScheduler()).thenReturn(scheduler);
        when(server.getCurrentTick()).thenAnswer(call -> tick);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.isOnline()).thenReturn(true);
        when(player.getInventory()).thenReturn(inventory);
        ItemStack cursor = mock(ItemStack.class);
        when(cursor.isEmpty()).thenReturn(true);
        when(player.getItemOnCursor()).thenReturn(cursor);
        org.bukkit.inventory.InventoryView view = mock(org.bukkit.inventory.InventoryView.class);
        when(view.convertSlot(12)).thenReturn(3);
        when(player.getOpenInventory()).thenReturn(view);
        when(wheat.getAmount()).thenReturn(10);
        when(wheat.clone()).thenReturn(wheat);
        when(wheat.isSimilar(wheat)).thenReturn(true);
        when(inventory.getItem(3)).thenReturn(wheat);
        ItemMatcher matcher = mock(ItemMatcher.class);
        when(matcher.idOf(wheat)).thenReturn("wheat");
        when(service.matcher()).thenReturn(matcher);
        listener = new GivenItemsListener(plugin, service, p -> true);
    }

    private Runnable given() {
        listener.onSlotChange(new PlayerInventorySlotChangeEvent(player, 12, null, wheat));
        ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).runTask(any(Plugin.class), task.capture());
        return task.getValue();
    }

    @Test
    void itemsGivenByAnotherPluginGoIntoTheSack() {
        when(service.pickup(player, "wheat", 10)).thenReturn(10);
        Runnable task = given();
        tick++;
        task.run();
        verify(service).pickup(player, "wheat", 10);
        verify(inventory).setItem(3, null);
    }

    @Test
    void itemsThePlayerMovedThemselvesStay() {
        listener.touch(player.getUniqueId());
        listener.onSlotChange(new PlayerInventorySlotChangeEvent(player, 12, null, wheat));
        verify(scheduler, never()).runTask(any(Plugin.class), any(Runnable.class));
    }

    @Test
    void aClickRightAfterCancelsIt() {
        Runnable task = given();
        tick++;
        listener.touch(player.getUniqueId());
        task.run();
        verify(service, never()).pickup(any(), anyString(), anyInt());
    }
}

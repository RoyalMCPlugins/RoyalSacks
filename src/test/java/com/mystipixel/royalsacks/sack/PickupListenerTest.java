package com.mystipixel.royalsacks.sack;

import org.bukkit.event.player.PlayerAttemptPickupItemEvent;
import com.mystipixel.royalsacks.item.ItemMatcher;
import org.bukkit.GameMode;
import org.bukkit.Server;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PickupListenerTest {

    private final UUID playerId = UUID.randomUUID();
    private SackService service;
    private ItemMatcher matcher;
    private Player player;
    private Item entity;
    private ItemStack ground;
    private ItemStack rest;
    private PluginManager plugins;
    private PickupListener listener;
    private int tick = 100;

    @BeforeEach
    void setUp() {
        service = mock(SackService.class);
        matcher = mock(ItemMatcher.class);
        when(service.matcher()).thenReturn(matcher);
        player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(playerId);
        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(player.getCanPickupItems()).thenReturn(true);
        when(player.hasPermission("royalsacks.use")).thenReturn(true);
        Server server = mock(Server.class);
        plugins = mock(PluginManager.class);
        when(player.getServer()).thenReturn(server);
        when(server.getPluginManager()).thenReturn(plugins);
        when(server.getCurrentTick()).thenAnswer(call -> tick);
        entity = mock(Item.class);
        when(entity.getUniqueId()).thenReturn(UUID.randomUUID());
        ground = mock(ItemStack.class);
        rest = mock(ItemStack.class);
        when(ground.clone()).thenReturn(rest);
        when(entity.getItemStack()).thenReturn(ground);
        when(matcher.idOf(ground)).thenReturn("cobblestone");
        listener = new PickupListener(service);
    }

    // Paper has shrunk the ground stack to what fits; the rest is in getRemaining()
    private EntityPickupItemEvent partialPickup(int fits, int remaining) {
        when(ground.getAmount()).thenReturn(fits);
        return new EntityPickupItemEvent(player, entity, remaining);
    }

    @Test
    void storesTheWholeStackWhenOnlyPartFitsTheInventory() {
        EntityPickupItemEvent event = partialPickup(10, 54);
        when(service.pickup(player, "cobblestone", 64)).thenReturn(64);

        listener.onPickup(event);

        assertTrue(event.isCancelled());
        verify(entity).remove();
        verify(entity, never()).setItemStack(any());
    }

    @Test
    void leavesEverythingTheSackCannotTakeOnTheGround() {
        EntityPickupItemEvent event = partialPickup(10, 54);
        when(service.pickup(player, "cobblestone", 64)).thenReturn(4);

        listener.onPickup(event);

        assertTrue(event.isCancelled());
        verify(rest).setAmount(60);
        verify(entity).setItemStack(rest);
        verify(entity, never()).remove();
    }

    @Test
    void aFullSackLeavesThePickupToPaper() {
        EntityPickupItemEvent event = partialPickup(10, 54);
        when(service.pickup(player, "cobblestone", 64)).thenReturn(0);

        listener.onPickup(event);

        assertFalse(event.isCancelled(), "Paper restores the full count itself when the event goes on");
        verify(entity, never()).remove();
        verify(entity, never()).setItemStack(any());
    }

    @Test
    void neverTakesAnItemReservedForSomeoneElse() {
        EntityPickupItemEvent event = partialPickup(64, 0);
        when(entity.getOwner()).thenReturn(UUID.randomUUID());

        listener.onPickup(event);

        assertFalse(event.isCancelled());
        verify(service, never()).pickup(any(), anyString(), anyInt());
    }

    @Test
    void takesAnItemReservedForThisPlayer() {
        EntityPickupItemEvent event = partialPickup(64, 0);
        when(entity.getOwner()).thenReturn(playerId);
        when(service.pickup(player, "cobblestone", 64)).thenReturn(64);

        listener.onPickup(event);

        verify(entity).remove();
    }

    @Test
    void respectsPlayersThatMayNotPickUpItems() {
        EntityPickupItemEvent event = partialPickup(64, 0);
        when(player.getCanPickupItems()).thenReturn(false);

        listener.onPickup(event);

        verify(service, never()).pickup(any(), anyString(), anyInt());
    }

    @Test
    void aFullInventoryStillFillsTheSackThroughAPickupEventOthersCanCancel() {
        when(ground.getAmount()).thenReturn(64);
        when(service.canTake(player, "cobblestone")).thenReturn(true);
        when(service.pickup(player, "cobblestone", 64)).thenReturn(64);
        doAnswer(call -> {
            listener.onPickup(call.getArgument(0));
            return null;
        }).when(plugins).callEvent(any(EntityPickupItemEvent.class));

        listener.onAttempt(new PlayerAttemptPickupItemEvent(player, entity, 64));

        ArgumentCaptor<EntityPickupItemEvent> fired = ArgumentCaptor.forClass(EntityPickupItemEvent.class);
        verify(plugins).callEvent(fired.capture());
        assertTrue(fired.getValue().isCancelled(), "the check event never counts as an inventory pickup");
        assertEquals(0, fired.getValue().getRemaining());
        verify(entity).remove();
    }

    @Test
    void aFullInventoryPickupCancelledByProtectionStoresNothing() {
        when(ground.getAmount()).thenReturn(64);
        when(service.canTake(player, "cobblestone")).thenReturn(true);
        // a protection plugin cancels it at LOW, so the HIGHEST ignoreCancelled handler never runs
        doAnswer(call -> {
            EntityPickupItemEvent e = call.getArgument(0);
            e.setCancelled(true);
            return null;
        }).when(plugins).callEvent(any(EntityPickupItemEvent.class));

        listener.onAttempt(new PlayerAttemptPickupItemEvent(player, entity, 64));

        verify(service, never()).pickup(any(), anyString(), anyInt());
        verify(entity, never()).remove();
    }

    @Test
    void aFullSackOrUnloadedSackCallsNoOtherPlugin() {
        when(ground.getAmount()).thenReturn(64);
        when(service.canTake(player, "cobblestone")).thenReturn(false);

        listener.onAttempt(new PlayerAttemptPickupItemEvent(player, entity, 64));

        verify(plugins, never()).callEvent(any());
    }

    @Test
    void anAttemptWherePartFitsWaitsForTheNormalPickup() {
        when(ground.getAmount()).thenReturn(64);
        when(service.canTake(player, "cobblestone")).thenReturn(true);

        listener.onAttempt(new PlayerAttemptPickupItemEvent(player, entity, 54));

        verify(plugins, never()).callEvent(any());
    }

    @Test
    void aRefusedFullInventoryPickupIsNotRetriedEveryTick() {
        when(ground.getAmount()).thenReturn(64);
        when(service.canTake(player, "cobblestone")).thenReturn(true);
        doAnswer(call -> {
            EntityPickupItemEvent e = call.getArgument(0);
            e.setCancelled(true);
            return null;
        }).when(plugins).callEvent(any(EntityPickupItemEvent.class));

        listener.onAttempt(new PlayerAttemptPickupItemEvent(player, entity, 64));
        tick += 1;
        listener.onAttempt(new PlayerAttemptPickupItemEvent(player, entity, 64));
        verify(plugins, org.mockito.Mockito.times(1)).callEvent(any());

        tick += PickupListener.QUIET_TICKS;
        listener.onAttempt(new PlayerAttemptPickupItemEvent(player, entity, 64));
        verify(plugins, org.mockito.Mockito.times(2)).callEvent(any());
    }
}

package com.mystipixel.royalsacks.hooks;

import com.mystipixel.royalsacks.item.ItemMatcher;
import com.mystipixel.royalsacks.sack.SackService;
import com.willfp.eco.core.events.DropQueuePushEvent;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TelekinesisListenerTest {

    private SackService service;
    private ItemMatcher matcher;
    private Player player;
    private TelekinesisListener listener;

    @BeforeEach
    void setUp() {
        service = mock(SackService.class);
        matcher = mock(ItemMatcher.class);
        when(service.matcher()).thenReturn(matcher);
        player = mock(Player.class);
        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(player.getCanPickupItems()).thenReturn(true);
        when(player.hasPermission("royalsacks.use")).thenReturn(true);
        listener = new TelekinesisListener(service);
    }

    private ItemStack stack(Material type, int amount, String id) {
        ItemStack stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(type);
        when(stack.getAmount()).thenReturn(amount);
        when(matcher.idOf(stack)).thenReturn(id);
        return stack;
    }

    @Test
    void storesWhatASackHoldsAndHandsBackTheRest() {
        ItemStack cobble = stack(Material.COBBLESTONE, 3, "cobblestone");
        ItemStack partly = stack(Material.STONE, 5, "coal");
        ItemStack partlyLeft = mock(ItemStack.class);
        when(partly.clone()).thenReturn(partlyLeft);
        ItemStack other = stack(Material.STONE, 1, null);
        when(service.pickup(player, "cobblestone", 3)).thenReturn(3);
        when(service.pickup(player, "coal", 5)).thenReturn(2);
        DropQueuePushEvent event = new DropQueuePushEvent(player, new ArrayList<>(List.of(cobble, partly, other)), null, 0, true);

        listener.onPush(event);

        List<? extends ItemStack> left = new ArrayList<>(event.getItems());
        assertEquals(2, left.size());
        assertSame(partlyLeft, left.get(0));
        verify(partlyLeft).setAmount(3);
        assertSame(other, left.get(1));
    }

    @Test
    void leavesGroundDropsToThePickupListener() {
        ItemStack cobble = stack(Material.COBBLESTONE, 3, "cobblestone");
        DropQueuePushEvent event = new DropQueuePushEvent(player, new ArrayList<>(List.of(cobble)), null, 0, false);

        listener.onPush(event);

        verify(service, never()).pickup(any(), anyString(), anyInt());
    }
}

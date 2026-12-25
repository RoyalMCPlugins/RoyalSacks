package com.mystipixel.royalsacks.hooks;

import com.mystipixel.royalsacks.sack.SackKey;
import com.mystipixel.royalsacks.sack.SackRegistry;
import com.mystipixel.royalsacks.sack.SackService;
import com.mystipixel.royalsacks.sack.SackState;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SacksExpansionTest {

    private MockedStatic<Bukkit> bukkit;
    private final BukkitScheduler scheduler = mock(BukkitScheduler.class);
    private final SackService service = mock(SackService.class);
    private final Player player = mock(Player.class);
    private final UUID id = UUID.randomUUID();
    private final Map<String, Long> contents = new HashMap<>(Map.of("wheat", 5L));
    private SacksExpansion expansion;

    @BeforeEach
    void setUp() {
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
        bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
        Plugin plugin = mock(Plugin.class);
        when(plugin.isEnabled()).thenReturn(true);
        when(player.getUniqueId()).thenReturn(id);
        when(player.isOnline()).thenReturn(true);
        SackKey key = new SackKey(id, "global");
        when(service.keyFor(player)).thenReturn(key);
        when(service.state(key)).thenAnswer(call -> new SackState(contents, Map.of()));
        when(service.registry()).thenReturn(mock(SackRegistry.class));
        expansion = new SacksExpansion(plugin, service, "test");
    }

    @AfterEach
    void tearDown() {
        bukkit.close();
    }

    private void offMain() {
        bukkit.when(Bukkit::isPrimaryThread).thenReturn(false);
    }

    private void onMain() {
        bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
    }

    @Test
    void theMainThreadAnswersAtOnce() {
        onMain();
        assertEquals("5", expansion.onRequest(player, "amount_wheat"));
    }

    @Test
    void anotherThreadGetsTheLastValueAndARefreshIsQueued() {
        offMain();
        assertEquals("", expansion.onRequest(player, "amount_wheat"), "nothing worked out yet");
        ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).runTask(any(Plugin.class), task.capture());

        onMain();
        task.getValue().run();
        offMain();
        assertEquals("5", expansion.onRequest(player, "amount_wheat"));

        contents.put("wheat", 9L);
        onMain();
        expansion.refresh(id);
        offMain();
        assertEquals("9", expansion.onRequest(player, "amount_wheat"));
    }

    @Test
    void oneRefreshIsQueuedAtATime() {
        offMain();
        expansion.onRequest(player, "amount_wheat");
        expansion.onRequest(player, "amount_wheat");
        verify(scheduler, times(1)).runTask(any(Plugin.class), any(Runnable.class));
    }

    @Test
    void playersWhoLeftAreForgotten() {
        onMain();
        expansion.onRequest(player, "amount_wheat");
        bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(null);
        expansion.refresh(id);
        offMain();
        assertEquals("", expansion.onRequest(player, "amount_wheat"));
    }
}

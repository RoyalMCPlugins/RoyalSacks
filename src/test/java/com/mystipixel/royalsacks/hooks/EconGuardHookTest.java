package com.mystipixel.royalsacks.hooks;

import com.mystipixel.econguard.api.EconGuard;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class EconGuardHookTest {

    @Test
    void reportsPaymentsOutAndRefundsInOnlyWhileEconGuardRuns() {
        EconGuard.ROWS.clear();
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn("Steve");
        PluginManager plugins = mock(PluginManager.class);
        Plugin econGuard = mock(Plugin.class);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getServer).thenReturn(mock(Server.class));
            bukkit.when(Bukkit::getPluginManager).thenReturn(plugins);
            EconGuardHook hook = new EconGuardHook(Logger.getAnonymousLogger());

            hook.upgradePaid(player, null, "mining", 500);
            assertEquals(List.of(), EconGuard.ROWS);

            when(plugins.getPlugin("EconGuard")).thenReturn(econGuard);
            when(econGuard.isEnabled()).thenReturn(true);
            hook.upgradePaid(player, null, "mining", 500);
            hook.upgradeRefunded(player, null, "mining", 500);
            assertEquals(List.of("Steve sacks/upgrade 500.0 out mining", "Steve sacks/upgrade-refund 500.0 in mining"),
                    EconGuard.ROWS);
        }
    }
}

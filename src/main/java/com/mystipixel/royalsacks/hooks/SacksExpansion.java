package com.mystipixel.royalsacks.hooks;

import com.mystipixel.royalsacks.sack.SackDefinition;
import com.mystipixel.royalsacks.sack.SackKey;
import com.mystipixel.royalsacks.sack.SackRegistry;
import com.mystipixel.royalsacks.sack.SackService;
import com.mystipixel.royalsacks.sack.SackState;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code %royalsacks_amount_<item>%}, {@code %royalsacks_capacity_<item>%}, {@code %royalsacks_tier_<sack>%},
 * {@code %royalsacks_stored_<sack>%} and {@code %royalsacks_pickup%}, for online players. The sack state lives on the
 * main thread; plugins that ask from another thread (TAB, some scoreboards) get the value last worked out on the
 * main thread, which is refreshed on the next tick.
 * Item ids keep their namespace: {@code %royalsacks_amount_ecoitems:enchanted_wheat%}. Only loaded when
 * PlaceholderAPI is.
 */
public final class SacksExpansion extends PlaceholderExpansion implements Listener {

    // stands in for a null answer (an unknown placeholder), which a ConcurrentHashMap can't hold
    private static final String NONE = new String("");
    // a cap on the placeholders remembered per player, so odd requests can't grow the cache without end
    static final int MAX_PER_PLAYER = 256;

    private final Plugin plugin;
    private final SackService service;
    private final String version;
    private final Map<UUID, Map<String, String>> cache = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> refreshQueued = new ConcurrentHashMap<>();

    public SacksExpansion(Plugin plugin, SackService service, String version) {
        this.plugin = plugin;
        this.service = service;
        this.version = version;
    }

    @Override
    public String getIdentifier() {
        return "royalsacks";
    }

    @Override
    public String getAuthor() {
        return "Mystipixel";
    }

    @Override
    public String getVersion() {
        return version;
    }

    // survive /papi reload, which drops every expansion that doesn't persist; unregistered in onDisable
    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String getRequiredPlugin() {
        return "RoyalSacks";
    }

    @Override
    public String onRequest(OfflinePlayer offline, String params) {
        if (offline == null || params == null) {
            return "";
        }
        UUID id = offline.getUniqueId();
        if (Bukkit.isPrimaryThread()) {
            if (!(offline instanceof Player player) || !player.isOnline()) {
                cache.remove(id);
                return "";
            }
            String value = compute(player, params);
            // kept only for players something asks about from another thread
            if (cache.containsKey(id)) {
                remember(id, params, value);
            }
            return value;
        }
        Map<String, String> known = cache.get(id);
        String value = known == null ? null : known.get(params);
        if (value == null) {
            // first ask: answered blank now, worked out on the next tick
            remember(id, params, "");
        }
        queueRefresh(id);
        return value == NONE ? null : value == null ? "" : value;
    }

    private void remember(UUID id, String params, String value) {
        Map<String, String> known = cache.computeIfAbsent(id, k -> new ConcurrentHashMap<>());
        if (known.size() < MAX_PER_PLAYER || known.containsKey(params)) {
            known.put(params, value == null ? NONE : value);
        }
    }

    private void queueRefresh(UUID id) {
        if (refreshQueued.putIfAbsent(id, Boolean.TRUE) != null || !plugin.isEnabled()) {
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, () -> refresh(id));
        } catch (RuntimeException disabled) {
            // the plugin was disabled meanwhile
            refreshQueued.remove(id);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cache.remove(event.getPlayer().getUniqueId());
    }

    // main thread: works out again every placeholder the player was asked for
    void refresh(UUID id) {
        refreshQueued.remove(id);
        Player player = Bukkit.getPlayer(id);
        Map<String, String> known = cache.get(id);
        if (player == null) {
            cache.remove(id);
            return;
        }
        if (known == null) {
            return;
        }
        for (String params : known.keySet()) {
            String value = compute(player, params);
            known.put(params, value == null ? NONE : value);
        }
    }

    private String compute(Player player, String params) {
        if (params.equals("pickup")) {
            return String.valueOf(service.pickupEnabled(player));
        }
        SackKey key = service.keyFor(player);
        SackState state = key == null ? null : service.state(key);
        if (state == null) {
            return "";
        }
        int split = params.indexOf('_');
        if (split <= 0) {
            return null;
        }
        String kind = params.substring(0, split);
        String arg = params.substring(split + 1);
        SackRegistry registry = service.registry();
        switch (kind) {
            case "amount" -> {
                return String.valueOf(state.amount(SackRegistry.normalize(arg)));
            }
            case "capacity" -> {
                SackDefinition sack = registry.sackOf(SackRegistry.normalize(arg));
                return sack == null ? "0" : String.valueOf(sack.capacity(state.tier(sack)));
            }
            case "tier" -> {
                SackDefinition sack = registry.get(arg);
                return sack == null ? "0" : String.valueOf(state.tier(sack));
            }
            case "stored" -> {
                SackDefinition sack = registry.get(arg);
                return sack == null ? "0" : String.valueOf(state.total(sack));
            }
            default -> {
                return null;
            }
        }
    }
}

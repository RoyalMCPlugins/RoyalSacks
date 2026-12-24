package com.mystipixel.royalsacks.hooks;

import com.mystipixel.royalsacks.message.MessageManager;
import com.mystipixel.royalsacks.sack.SackKey;
import com.mystipixel.royalsacks.sack.SackService;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * Follows RoyalSkyblock's profile and coop events, registered by class name so RoyalSacks needs no build
 * dependency and still loads without RoyalSkyblock (or with a version that lacks some of them).
 *
 * <ul>
 *   <li>{@code ProfilePreSwitchEvent}: a withdrawal or upgrade still waiting on the database blocks a switch
 *       the player asked for (its result belongs to the profile being left).</li>
 *   <li>{@code ProfileSwitchEvent}: the new profile's sacks are read at once, the old ones written and dropped.</li>
 *   <li>{@code CoopPayoutEvent}: the removed member's sacks for the coop move to the profile they land on,
 *       sizes included.</li>
 *   <li>{@code CoopForfeitClaimEvent}: a former member's forfeited sack contents go to the claiming member.</li>
 *   <li>{@code CoopForfeitExpireEvent} and {@code ProfileDeleteEvent}: the rows nobody can reach are deleted.
 *       A deleted coop's former members keep theirs until their payout.</li>
 * </ul>
 *
 * Sacks are scoped by the profile id (see {@code sacks.scope-placeholder}), so these only act when scoping
 * is per profile.
 */
public final class SkyblockEvents implements Listener {

    private static final String API = "com.mystipixel.royalskyblock.api.";

    private final Plugin plugin;
    private final SackService service;
    private final MessageManager messages;
    private final Logger log;

    public SkyblockEvents(Plugin plugin, SackService service, MessageManager messages) {
        this.plugin = plugin;
        this.service = service;
        this.messages = messages;
        this.log = plugin.getLogger();
    }

    /** Registers what this RoyalSkyblock offers; returns how many events were hooked. */
    public int register() {
        int hooked = 0;
        hooked += hook("ProfilePreSwitchEvent", EventPriority.HIGH, true, this::preSwitch);
        hooked += hook("ProfileSwitchEvent", EventPriority.MONITOR, false, this::switched);
        hooked += hook("CoopPayoutEvent", EventPriority.MONITOR, false, this::payout);
        hooked += hook("CoopForfeitClaimEvent", EventPriority.MONITOR, false, this::claim);
        hooked += hook("CoopForfeitExpireEvent", EventPriority.MONITOR, false, this::expire);
        hooked += hook("ProfileDeleteEvent", EventPriority.MONITOR, false, this::deleted);
        return hooked;
    }

    private int hook(String name, EventPriority priority, boolean ignoreCancelled, Consumer<Event> handler) {
        Class<? extends Event> type;
        try {
            type = Class.forName(API + name, false, findLoader()).asSubclass(Event.class);
        } catch (ClassNotFoundException | ClassCastException | LinkageError absent) {
            return 0;
        }
        Class<? extends Event> exact = type;
        plugin.getServer().getPluginManager().registerEvent(type, this, priority, (listener, event) -> {
            if (exact.isInstance(event)) {
                try {
                    handler.accept(event);
                } catch (RuntimeException e) {
                    log.log(java.util.logging.Level.WARNING, "RoyalSkyblock " + name + " handler failed", e);
                }
            }
        }, plugin, ignoreCancelled);
        return 1;
    }

    // RoyalSkyblock's own class loader: plugin class loaders don't see each other's classes without a depend
    private ClassLoader findLoader() {
        Plugin skyblock = plugin.getServer().getPluginManager().getPlugin("RoyalSkyblock");
        return skyblock != null ? skyblock.getClass().getClassLoader() : plugin.getClass().getClassLoader();
    }

    void preSwitch(Event event) {
        Player player = call(event, "getPlayer", Player.class);
        Boolean forced = call(event, "isForced", Boolean.class);
        if (player == null || Boolean.TRUE.equals(forced) || !service.busy(player.getUniqueId())) {
            return;
        }
        call(event, "setCancelled", Object.class, true);
        call(event, "setDenyMessage", Object.class, messages.get("busy"));
    }

    void switched(Event event) {
        Player player = call(event, "getPlayer", Player.class);
        if (player != null) {
            service.switched(player);
        }
    }

    void payout(Event event) {
        Player player = call(event, "getPlayer", Player.class);
        UUID from = call(event, "getFromProfile", UUID.class);
        UUID to = call(event, "getToProfile", UUID.class);
        if (player == null || from == null || to == null || !perProfile()) {
            return;
        }
        UUID id = player.getUniqueId();
        service.move(new SackKey(id, from.toString()), new SackKey(id, to.toString()), true);
    }

    void claim(Event event) {
        Player player = call(event, "getPlayer", Player.class);
        UUID profile = call(event, "getProfileId", UUID.class);
        UUID former = call(event, "getFormerMember", UUID.class);
        if (player == null || profile == null || former == null || !perProfile()) {
            return;
        }
        // contents only: the claimer keeps their own sizes
        service.move(new SackKey(former, profile.toString()), new SackKey(player.getUniqueId(), profile.toString()), false);
    }

    void expire(Event event) {
        UUID profile = call(event, "getProfileId", UUID.class);
        UUID former = call(event, "getFormerMember", UUID.class);
        if (profile != null && former != null && perProfile()) {
            service.delete(new SackKey(former, profile.toString()), "forfeit claim window ended");
        }
    }

    void deleted(Event event) {
        UUID profile = call(event, "getProfileId", UUID.class);
        UUID owner = call(event, "getOwner", UUID.class);
        if (profile != null && owner != null && perProfile()) {
            // former members are still owed theirs: CoopPayoutEvent moves those later
            service.delete(new SackKey(owner, profile.toString()), "profile deleted");
        }
    }

    private boolean perProfile() {
        return service.perProfile();
    }

    @SuppressWarnings("unchecked")
    private <T> T call(Event event, String method, Class<T> type, Object... args) {
        try {
            for (Method m : event.getClass().getMethods()) {
                if (m.getName().equals(method) && m.getParameterCount() == args.length) {
                    Object out = m.invoke(event, args);
                    return type.isInstance(out) ? (T) out : null;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            log.fine("RoyalSkyblock " + event.getEventName() + "." + method + " failed: " + e);
        }
        return null;
    }
}

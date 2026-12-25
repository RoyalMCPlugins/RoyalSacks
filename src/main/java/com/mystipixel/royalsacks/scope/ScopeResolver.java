package com.mystipixel.royalsacks.scope;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Decides which scope a player's sacks belong to.
 *
 * <p>While RoyalSkyblock runs, the scope is the player's active profile id, asked from RoyalSkyblock itself
 * ({@code RoyalSkyblockApi.activeProfileId}); PlaceholderAPI isn't needed and a blank setting is ignored. Only a
 * placeholder of another profile plugin, with PlaceholderAPI installed, is used instead. Without RoyalSkyblock
 * the placeholder decides as before: the active-profile id when its expansion is registered, otherwise one
 * {@link #GLOBAL} set of sacks per player.
 *
 * <p>In per-profile mode a player with no active profile (still loading, or RoyalSkyblock gone meanwhile) gets
 * {@code null}, never {@link #GLOBAL}: the global sacks are shared by every profile, so falling back to them
 * would move items between profiles. Per-profile mode stays latched once seen, until a restart.
 */
public final class ScopeResolver {

    public static final String GLOBAL = "global";
    static final String SKYBLOCK_PLACEHOLDER = "%royalskyblock_profile_id%";

    /** RoyalSkyblock's answer for the active profile. */
    interface Profiles {
        /** Whether RoyalSkyblock is enabled and can be asked. */
        boolean running();

        /** The player's active profile id, or null while none is loaded. */
        UUID active(UUID player);
    }

    private final boolean placeholderApi;
    private final String placeholder;
    private final String expansion;
    private final Profiles skyblock;
    private final Consumer<String> warn;
    private boolean seenExpansion;
    private boolean seenSkyblock;
    private boolean warned;

    public ScopeResolver(String placeholder) {
        this(placeholder, null, null);
    }

    /** As above, keeping {@code previous}'s per-profile latch when the placeholder is unchanged (a reload). */
    public ScopeResolver(String placeholder, ScopeResolver previous, Consumer<String> warn) {
        this(placeholder, previous, warn, Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI"),
                new SkyblockApi(warn));
    }

    ScopeResolver(String placeholder, ScopeResolver previous, Consumer<String> warn, boolean placeholderApi,
                  Profiles skyblock) {
        this.placeholder = placeholder == null ? "" : placeholder.trim();
        this.expansion = expansionOf(this.placeholder);
        this.placeholderApi = placeholderApi;
        this.skyblock = skyblock;
        this.warn = warn == null ? message -> { } : warn;
        this.seenExpansion = previous != null && previous.seenExpansion && previous.placeholder.equals(this.placeholder);
        this.seenSkyblock = previous != null && previous.seenSkyblock;
        this.warned = previous != null && previous.warned && previous.placeholder.equals(this.placeholder);
    }

    /** The scope for {@code player}'s sacks, or {@code null} if per-profile and no profile resolves. */
    public String scopeFor(Player player) {
        if (fromSkyblock()) {
            if (!skyblock.running()) {
                return null;   // RoyalSkyblock went away: refuse rather than share
            }
            UUID id = skyblock.active(player.getUniqueId());
            return id == null ? null : id.toString();
        }
        if (!perProfile()) {
            return GLOBAL;
        }
        if (!registered()) {
            return null;   // per-profile, but the expansion went away: refuse rather than share
        }
        String resolved = me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(player, placeholder);
        if (resolved != null) {
            resolved = resolved.trim();
            // still containing '%' means no expansion handled it
            if (!resolved.isEmpty() && !resolved.contains("%")) {
                return resolved;
            }
        }
        return null;
    }

    /**
     * Whether sacks are scoped per profile. Checked live rather than at enable, because plugins and expansions
     * can come up after this one, and latched once seen.
     */
    public boolean perProfile() {
        if (fromSkyblock()) {
            return true;
        }
        seenExpansion = perProfile(registered(), seenExpansion);
        return seenExpansion || ownerEnabled();
    }

    /** Whether scopes are RoyalSkyblock profile ids, so RoyalSkyblock's profile and coop events apply to them. */
    public boolean byProfileId() {
        return fromSkyblock() || (placeholder.equalsIgnoreCase(SKYBLOCK_PLACEHOLDER) && perProfile());
    }

    // RoyalSkyblock answers, unless the owner chose another profile plugin's placeholder (that needs PlaceholderAPI)
    boolean fromSkyblock() {
        if (otherProfilePlugin()) {
            return false;
        }
        if (!seenSkyblock && skyblock.running()) {
            seenSkyblock = true;
            if (!warned && !placeholder.equalsIgnoreCase(SKYBLOCK_PLACEHOLDER)) {
                warned = true;
                warn.accept("sacks.scope-placeholder is " + (placeholder.isEmpty() ? "blank" : "'" + placeholder + "'")
                        + ", but RoyalSkyblock is running: each profile has its own sacks.");
            }
        }
        return seenSkyblock;
    }

    private boolean otherProfilePlugin() {
        return placeholderApi && expansion != null && !placeholder.equalsIgnoreCase(SKYBLOCK_PLACEHOLDER);
    }

    // RoyalSkyblock is enabled but hasn't registered %royalskyblock_...% yet: still per profile
    private boolean ownerEnabled() {
        if (!placeholderApi || expansion == null) {
            return false;
        }
        for (Plugin plugin : Bukkit.getPluginManager().getPlugins()) {
            if (plugin.isEnabled() && plugin.getName().toLowerCase(Locale.ROOT).equals(expansion)) {
                return true;
            }
        }
        return false;
    }

    static boolean perProfile(boolean registeredNow, boolean seenBefore) {
        return registeredNow || seenBefore;
    }

    // RoyalSkyblockApi, by reflection so RoyalSkyblock stays optional
    private static final class SkyblockApi implements Profiles {
        private final Method activeProfileId;

        SkyblockApi(Consumer<String> warn) {
            Method found = null;
            if (Bukkit.getPluginManager().getPlugin("RoyalSkyblock") != null) {
                try {
                    found = Class.forName("com.mystipixel.royalskyblock.api.RoyalSkyblockApi")
                            .getMethod("activeProfileId", UUID.class);
                } catch (ReflectiveOperationException | LinkageError tooOld) {
                    if (warn != null) {
                        warn.accept("This RoyalSkyblock can't tell RoyalSacks the active profile; update RoyalSkyblock.");
                    }
                }
            }
            this.activeProfileId = found;
        }

        @Override
        public boolean running() {
            return activeProfileId != null && Bukkit.getPluginManager().isPluginEnabled("RoyalSkyblock");
        }

        @Override
        public UUID active(UUID player) {
            try {
                return (UUID) activeProfileId.invoke(null, player);
            } catch (ReflectiveOperationException | ClassCastException e) {
                return null;
            }
        }
    }

    private boolean registered() {
        return placeholderApi && expansion != null
                && me.clip.placeholderapi.PlaceholderAPI.isRegistered(expansion);
    }

    // %royalskyblock_profile_id% -> "royalskyblock"
    static String expansionOf(String placeholder) {
        if (placeholder == null || !placeholder.startsWith("%")) {
            return null;
        }
        int underscore = placeholder.indexOf('_');
        if (underscore <= 1) {
            return null;
        }
        return placeholder.substring(1, underscore).toLowerCase(Locale.ROOT);
    }
}

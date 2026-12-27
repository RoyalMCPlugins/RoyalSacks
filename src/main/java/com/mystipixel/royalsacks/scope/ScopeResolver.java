package com.mystipixel.royalsacks.scope;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.Locale;
import java.util.function.Consumer;

/**
 * The {@code sacks.scope-placeholder} setting. It only counts on a server without RoyalSkyblock (the shared
 * profile helper decides that, see {@link SackScopes}), and only when it names another profile plugin's
 * placeholder and PlaceholderAPI is installed: then each of that plugin's profiles has its own sacks. Otherwise
 * each player has one {@link #GLOBAL} set.
 *
 * <p>Per profile, an unresolved placeholder yields {@code null}, never {@link #GLOBAL}: the global sacks are shared
 * by every profile. That mode starts as soon as the plugin that owns the expansion is enabled and stays latched
 * once the expansion has been seen, until a restart.
 */
public final class ScopeResolver {

    public static final String GLOBAL = "global";
    static final String SKYBLOCK_PLACEHOLDER = "%royalskyblock_profile_id%";

    private final boolean placeholderApi;
    private final String placeholder;
    private final String expansion;
    private final Consumer<String> warn;
    private boolean seenExpansion;
    private boolean warned;

    public ScopeResolver(String placeholder) {
        this(placeholder, null, null);
    }

    /** As above, keeping {@code previous}'s latch and console note when the placeholder is unchanged (a reload). */
    public ScopeResolver(String placeholder, ScopeResolver previous, Consumer<String> warn) {
        this(placeholder, previous, warn, Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI"));
    }

    ScopeResolver(String placeholder, ScopeResolver previous, Consumer<String> warn, boolean placeholderApi) {
        this.placeholder = placeholder == null ? "" : placeholder.trim();
        this.expansion = expansionOf(this.placeholder);
        this.placeholderApi = placeholderApi;
        this.warn = warn == null ? message -> { } : warn;
        boolean same = previous != null && previous.placeholder.equals(this.placeholder);
        this.seenExpansion = same && previous.seenExpansion;
        this.warned = same && previous.warned;
    }

    /** Whether the setting names another profile plugin's placeholder that can be asked. */
    public boolean otherProfilePlugin() {
        return placeholderApi && expansion != null && !placeholder.equalsIgnoreCase(SKYBLOCK_PLACEHOLDER);
    }

    /**
     * The scope for {@code player}'s sacks on a server without RoyalSkyblock: another profile plugin's profile,
     * {@code null} when that plugin is per profile but has none for them, otherwise {@link #GLOBAL}.
     */
    public String scopeFor(Player player) {
        if (!otherProfilePlugin() || !perProfile()) {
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

    /** For RoyalSkyblock running: says once that the setting is not used, unless it is RoyalSkyblock's own. */
    public void skyblockRuns() {
        if (warned || placeholder.equalsIgnoreCase(SKYBLOCK_PLACEHOLDER)) {
            return;
        }
        warned = true;
        warn.accept("sacks.scope-placeholder is " + (placeholder.isEmpty() ? "blank" : "'" + placeholder + "'")
                + ", but RoyalSkyblock is running: each profile has its own sacks, and the setting is not used."
                + (placeholder.isEmpty() ? "" : " Sacks saved under that placeholder before stay where they"
                + " are; see them with /sacks admin view <player> <scope>."));
    }

    private boolean perProfile() {
        seenExpansion = perProfile(registered(), seenExpansion);
        return seenExpansion || ownerEnabled();
    }

    // the plugin that owns the expansion is enabled but hasn't registered it yet: still per profile
    private boolean ownerEnabled() {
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

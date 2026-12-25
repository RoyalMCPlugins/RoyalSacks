package com.mystipixel.royalsacks.scope;

import com.mystipixel.royalcommon.profile.ProfileAnswer;
import com.mystipixel.royalcommon.profile.ProfileKey;
import com.mystipixel.royalcommon.profile.ProfileScope;
import com.mystipixel.royalsacks.sack.SackKey;
import com.mystipixel.royalsacks.sack.Scopes;
import org.bukkit.entity.Player;

import java.util.function.Supplier;

/**
 * Asks the shared profile helper first: with RoyalSkyblock, the active profile's sacks (or none while it loads,
 * while things are moved, or while the helper keeps them closed). Without RoyalSkyblock, one set per player,
 * unless the scope-placeholder setting names another profile plugin's placeholder.
 */
public final class SackScopes implements Scopes {

    private final ProfileScope profiles;
    private final Supplier<ScopeResolver> placeholder;

    public SackScopes(ProfileScope profiles, Supplier<ScopeResolver> placeholder) {
        this.profiles = profiles;
        this.placeholder = placeholder;
    }

    @Override
    public SackKey keyFor(Player player) {
        ProfileAnswer answer = profiles.now(player.getUniqueId());
        ScopeResolver resolver = placeholder.get();
        return switch (answer.mode()) {
            case PER_PROFILE -> {
                if (resolver != null) {
                    resolver.skyblockRuns();
                }
                yield new SackKey(player.getUniqueId(), answer.key().scope());
            }
            case PER_PLAYER -> {
                String scope = resolver == null ? ScopeResolver.GLOBAL : resolver.scopeFor(player);
                yield scope == null ? null : new SackKey(player.getUniqueId(), scope);
            }
            case NOT_NOW -> null;
        };
    }

    @Override
    public String whyNot(Player player) {
        ProfileAnswer.Reason reason = profiles.now(player.getUniqueId()).reason();
        if (reason == null || reason == ProfileAnswer.Reason.PROFILE_LOADING) {
            return "no-profile";
        }
        return reason.passing() ? "loading" : "sacks-closed";
    }

    @Override
    public SackKey whereNow(SackKey key) {
        ProfileKey now = profiles.whereNow(new ProfileKey(key.owner(), key.scope()));
        return new SackKey(now.player(), now.scope());
    }

    @Override
    public boolean byProfileId() {
        return !profiles.isPerPlayer();
    }
}

package com.mystipixel.royalsacks.sack;

import com.mystipixel.royalsacks.scope.ScopeResolver;
import org.bukkit.entity.Player;

import java.util.function.Supplier;

/** Whose sacks a player uses right now. The plugin's is {@code scope.SackScopes}. */
public interface Scopes {

    /** The key of the sacks the player uses now, or null when there are none to use now. */
    SackKey keyFor(Player player);

    /** The message to send when {@link #keyFor} is null: {@code no-profile}, {@code loading} or {@code sacks-closed}. */
    default String whyNot(Player player) {
        return "no-profile";
    }

    /** Where something that comes back late for {@code key} belongs: the key, or where its sacks were moved. */
    default SackKey whereNow(SackKey key) {
        return key;
    }

    /** Whether keys are RoyalSkyblock profile ids. */
    boolean byProfileId();

    /** Only the placeholder setting, as on a server without RoyalSkyblock; for tests. */
    static Scopes of(Supplier<ScopeResolver> resolver) {
        return new Scopes() {
            @Override
            public SackKey keyFor(Player player) {
                String scope = resolver.get().scopeFor(player);
                return scope == null ? null : new SackKey(player.getUniqueId(), scope);
            }

            @Override
            public boolean byProfileId() {
                return false;
            }
        };
    }
}

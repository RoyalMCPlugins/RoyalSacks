package com.mystipixel.royalsacks.api;

import com.mystipixel.royalsacks.sack.SackKey;
import com.mystipixel.royalsacks.sack.SackService;
import com.mystipixel.royalsacks.sack.SackState;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.concurrent.CompletableFuture;

/**
 * RoyalSacks for other plugins. Static methods with JDK and Bukkit types only, so a caller can reach them by
 * reflection without compiling against RoyalSacks. Main thread.
 *
 * <pre>{@code
 * Method deposit = Class.forName("com.mystipixel.royalsacks.api.SacksApi")
 *         .getMethod("deposit", Player.class, ItemStack.class);
 * int stored = (int) deposit.invoke(null, player, stack);
 * }</pre>
 */
public final class SacksApi {

    private static volatile SackService service;

    private SacksApi() {
    }

    public static void bind(SackService bound) {
        service = bound;
    }

    /** Whether RoyalSacks is enabled. */
    public static boolean available() {
        return service != null;
    }

    /**
     * Puts as much of {@code stack} as fits into the player's sack, ignoring their pickup setting, and returns
     * how many went in. The stack itself is not changed: take that many from wherever it came from. Returns 0
     * when no sack holds the item, it is full, or the player's sacks haven't been read yet.
     */
    public static int deposit(Player player, ItemStack stack) {
        SackService s = service;
        if (s == null || stack == null) {
            return 0;
        }
        String itemId = s.matcher().idOf(stack);
        return itemId == null ? 0 : s.deposit(player, itemId, stack.getAmount(), false);
    }

    /**
     * As {@link #deposit}, but only when the player has auto-pickup on, and with the usual action bar and
     * full-sack warning: for items a player collects (from a minion, a chest...) rather than gets from a plugin.
     */
    public static int pickup(Player player, ItemStack stack) {
        SackService s = service;
        if (s == null || stack == null) {
            return 0;
        }
        String itemId = s.matcher().idOf(stack);
        return itemId == null ? 0 : s.pickup(player, itemId, stack.getAmount());
    }

    /** How many of a sack item id the player holds in their current sacks, or -1 when not known yet. */
    public static long amount(Player player, String itemId) {
        SackService s = service;
        if (s == null) {
            return -1;
        }
        SackKey key = s.keyFor(player);
        SackState state = key == null ? null : s.state(key);
        return state == null ? -1 : state.amount(itemId);
    }

    /**
     * How many more of a sack item id fit in the player's current sack, or -1 when not known yet (no sack holds
     * the item, the sacks haven't been read, or no profile).
     */
    public static long room(Player player, String itemId) {
        SackService s = service;
        if (s == null) {
            return -1;
        }
        return s.room(player, itemId);
    }

    /**
     * Takes exactly {@code amount} of a sack item id out of the player's current sack, or nothing. The future
     * completes on the main thread, true once the database has removed them; the caller then owns the items
     * (and must put them back with {@link #deposit} if it can't use them).
     */
    public static CompletableFuture<Boolean> take(Player player, String itemId, long amount) {
        SackService s = service;
        if (s == null || amount <= 0) {
            return CompletableFuture.completedFuture(false);
        }
        return s.takeFor(player, itemId, amount);
    }

    /** The sack item id a stack counts as, or null when no sack holds it. */
    public static String itemId(ItemStack stack) {
        SackService s = service;
        return s == null ? null : s.matcher().idOf(stack);
    }
}

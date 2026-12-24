package com.mystipixel.royalsacks.hooks;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;

/**
 * RoyalBazaar's {@code BazaarMarket} service, reached by reflection so RoyalSacks builds and runs without it.
 * Only the "sell from storage" part is used (contracts/RoyalBazaar.md v2): the Bazaar runs every check, prices
 * and pays, and calls back to take the items out of the sack, or to give them back when the sale fails.
 * Main thread.
 */
public final class BazaarHook {

    private static final String MARKET = "com.mystipixel.royalbazaar.api.BazaarMarket";

    /** What a sale from sacks did, read from the Bazaar's {@code SellAll}. */
    public record Sold(int items, long amount, double total, String message, List<String> skippedIds) {
    }

    private Object market;
    private Method idOf;
    private Method sellAllFrom;

    /** Whether a RoyalBazaar that can sell from storage is running. */
    public boolean available() {
        return resolve();
    }

    /** The Bazaar listing id a stack sells as, or null. */
    public String idOf(ItemStack stack) {
        if (!resolve()) {
            return null;
        }
        try {
            Object id = idOf.invoke(market, stack);
            return id instanceof String s ? s : null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /** Sells from storage; null when the Bazaar is not there. The future completes on the main thread. */
    public CompletableFuture<Sold> sellAll(Player player, Map<String, Long> amounts,
                                           BiFunction<String, Long, CompletableFuture<Boolean>> take,
                                           BiConsumer<String, Long> giveBack) {
        if (!resolve()) {
            return null;
        }
        try {
            CompletableFuture<?> result = (CompletableFuture<?>) sellAllFrom.invoke(market, player, amounts, take, giveBack);
            return result.thenApply(BazaarHook::read);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Sold read(Object sellAll) {
        try {
            Class<?> type = sellAll.getClass();
            List<String> skipped = (List<String>) type.getMethod("skippedIds").invoke(sellAll);
            return new Sold((int) type.getMethod("items").invoke(sellAll), (long) type.getMethod("amount").invoke(sellAll),
                    (double) type.getMethod("total").invoke(sellAll), (String) type.getMethod("message").invoke(sellAll),
                    skipped == null ? List.of() : skipped);
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException("Unexpected RoyalBazaar result " + sellAll, e);
        }
    }

    // looked up again until found: RoyalBazaar registers its service once its market is ready
    private boolean resolve() {
        Plugin bazaar = Bukkit.getPluginManager().getPlugin("RoyalBazaar");
        if (bazaar == null || !bazaar.isEnabled()) {
            market = null;
            return false;
        }
        try {
            Class<?> type = Class.forName(MARKET, false, bazaar.getClass().getClassLoader());
            RegisteredServiceProvider<?> rsp = Bukkit.getServicesManager().getRegistration(type);
            Object provider = rsp == null ? null : rsp.getProvider();
            if (provider == null) {
                market = null;
                return false;
            }
            if (provider != market) {
                idOf = type.getMethod("idOf", ItemStack.class);
                sellAllFrom = type.getMethod("sellAllFrom", Player.class, Map.class, BiFunction.class, BiConsumer.class);
                market = provider;
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // an older RoyalBazaar without selling from storage
            market = null;
            return false;
        }
    }
}

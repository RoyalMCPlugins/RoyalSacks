package com.mystipixel.royalsacks.sack;

import net.milkbowl.vault.economy.Economy;
import com.mystipixel.royalcommon.storage.BusyGuard;
import com.mystipixel.royalcommon.storage.DbExecutor;
import com.mystipixel.royalsacks.hooks.BazaarHook;
import com.mystipixel.royalsacks.hooks.EconGuardHook;
import com.mystipixel.royalsacks.hooks.SkyblockSave;
import com.mystipixel.royalsacks.hooks.VaultHook;
import com.mystipixel.royalsacks.item.ItemMatcher;
import com.mystipixel.royalsacks.message.MessageManager;
import com.mystipixel.royalsacks.scope.ScopeResolver;
import com.mystipixel.royalsacks.storage.SackStorage;
import com.mystipixel.royalsacks.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.time.Duration;
import java.sql.SQLDataException;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Everything players do with their sacks. Main thread, apart from the work it hands to the database thread.
 *
 * <p>Items only ever leave a sack after the database has taken them out ({@link SackStorage#withdraw}), and
 * anything that can't be handed over goes back in, so a double click, a lag spike or a second server can lose
 * a pending pickup at worst but never duplicate one.
 */
public final class SackService {

    public enum Withdraw { STACK, FILL }

    private static final long LOAD_RETRY_MILLIS = 5000;
    private static final long SALE_TIMEOUT_SECONDS = 60;

    /** payFromSacks: upgrade item costs may come out of the player's sacks as well as their inventory. */
    public record Settings(boolean pickupByDefault, boolean notifyActionBar, long fullWarnMillis, boolean payFromSacks) {

        public Settings(boolean pickupByDefault, boolean notifyActionBar, long fullWarnMillis) {
            this(pickupByDefault, notifyActionBar, fullWarnMillis, false);
        }
    }

    private final DbExecutor db;
    private final SackStorage storage;
    private final MessageManager messages;
    private final VaultHook vault;
    private final EconGuardHook econGuard;
    private final SkyblockSave skyblock;
    private final Logger log;
    private final Scopes scopes;
    private SackRegistry registry;
    private ItemMatcher matcher;
    private Settings settings;

    private final Map<SackKey, SackState> states = new HashMap<>();
    private final Map<SackKey, CompletableFuture<SackState>> loading = new HashMap<>();
    private final Map<UUID, Boolean> pickup = new HashMap<>();
    // told before this plugin puts items into an inventory, so they aren't taken for items given by others
    private Consumer<UUID> handing = id -> { };
    // per player: the sacks ("sack:<id>") and items ("item:<id>") auto-pickup is off for
    private final Map<UUID, Set<String>> pickupOff = new HashMap<>();
    private final PendingDeltas pending = new PendingDeltas();
    private final Map<UUID, Long> picked = new HashMap<>();
    private final Map<String, Long> fullWarned = new HashMap<>();
    private final BusyGuard<UUID> busy = new BusyGuard<>();
    // writes handed to the database thread and not yet confirmed, by sequence; a load counts those queued after it
    private final Map<Long, Unconfirmed> unconfirmed = new LinkedHashMap<>();
    private long writeSeq;
    private final Map<SackKey, Long> loadFailedAt = new HashMap<>();
    // withdrawals and upgrades whose database result hasn't been acted on yet; finished in shutdown() if need be
    private final Map<Long, Finisher> finishing = new LinkedHashMap<>();
    private long finishSeq;
    private boolean closing;

    private record HeldRefund(SackKey key, List<ItemStack> items) {
    }

    private final Map<UUID, HeldRefund> heldRefunds = new HashMap<>();

    // players whose sack took items they had dropped themselves: saved once the next flush has written the sack,
    // so a crash can't hand the dropped items back through an older inventory save as well
    private final Set<UUID> saveDue = new HashSet<>();

    // moves the database refused, tried again with each flush

    private record Unconfirmed(List<SackStorage.Delta> deltas, CompletableFuture<Void> result) {
    }

    // landed reads the database to tell whether the write went through (null when it can't); what names it in logs
    private record Finisher(CompletableFuture<Boolean> result, BiConsumer<Boolean, Throwable> finish,
                            Callable<Boolean> landed, String what) {
    }

    // how long shutdown() waits, beyond the database thread's own timeout, for a write that was still running
    static final Duration STUCK_WAIT = Duration.ofSeconds(5);
    Duration stuckWait = STUCK_WAIT;
    // how long shutdown() reads the database to tell whether such a write was saved
    static final Duration LANDED_CHECK = Duration.ofSeconds(2);

    public SackService(DbExecutor db, SackStorage storage, MessageManager messages, VaultHook vault,
                       EconGuardHook econGuard, SkyblockSave skyblock,
                       Logger log, Supplier<ScopeResolver> scopes) {
        this(db, storage, messages, vault, econGuard, skyblock, log, Scopes.of(scopes));
    }

    public SackService(DbExecutor db, SackStorage storage, MessageManager messages, VaultHook vault,
                       EconGuardHook econGuard, SkyblockSave skyblock, Logger log, Scopes scopes) {
        this.db = db;
        this.storage = storage;
        this.messages = messages;
        this.vault = vault;
        this.econGuard = econGuard;
        this.skyblock = skyblock;
        this.log = log;
        this.scopes = scopes;
    }

    public void configure(SackRegistry registry, ItemMatcher matcher, Settings settings) {
        this.registry = registry;
        this.matcher = matcher;
        this.settings = settings;
    }

    public SackRegistry registry() {
        return registry;
    }

    public ItemMatcher matcher() {
        return matcher;
    }

    public Settings settings() {
        return settings;
    }

    public VaultHook vault() {
        return vault;
    }

    /** The key for the player's current scope, or null when per-profile and they have no profile. */
    public SackKey keyFor(Player player) {
        return scopes.keyFor(player);
    }

    /** The loaded state for a key, or null when it hasn't been read yet. */
    public SackState state(SackKey key) {
        return states.get(key);
    }

    public void join(Player player) {
        UUID id = player.getUniqueId();
        boolean fallback = settings.pickupByDefault();
        db.submit("pickup setting " + id, () -> storage.pickupEnabled(id, fallback))
                .thenAcceptAsync(on -> {
                    if (Bukkit.getPlayer(id) != null) {
                        pickup.putIfAbsent(id, on);
                    }
                }, db.mainThread());
        db.submit("pickup choices " + id, () -> storage.pickupOff(id))
                .thenAcceptAsync(off -> {
                    if (Bukkit.getPlayer(id) != null) {
                        // a switch turned off while this was read is kept
                        pickupOff.computeIfAbsent(id, k -> new HashSet<>()).addAll(off);
                    }
                }, db.mainThread());
        SackKey key = keyFor(player);
        if (key != null) {
            load(key);
            if (!scopes.byProfileId()) {
                // with profiles the helper says when a profile is in use (profileLoaded); without, it's now
                payOwed(player, key);
            }
        }
    }

    /** Writes what is pending for the player and forgets their sacks on this server. */
    public void quit(Player player) {
        UUID id = player.getUniqueId();
        releaseHeld(id, player.getName());
        List<SackKey> keys = new ArrayList<>();
        for (SackKey key : states.keySet()) {
            if (key.owner().equals(id)) {
                keys.add(key);
            }
        }
        for (SackKey key : keys) {
            write(pending.drain(key));
            states.remove(key);
        }
        pickup.remove(id);
        pickupOff.remove(id);
        picked.remove(id);
    }

    /** Reads the key's sacks from the database (writing anything pending first). Completes on the main thread. */
    public CompletableFuture<SackState> load(SackKey key) {
        if (closing) {
            return CompletableFuture.failedFuture(new IllegalStateException("RoyalSacks is shutting down"));
        }
        CompletableFuture<SackState> inFlight = loading.get(key);
        // a finished one stays in the map until its cleanup runs; a fresh read is wanted then
        if (inFlight != null && !inFlight.isDone()) {
            return inFlight;
        }
        write(pending.drain(key));
        long readAfter = writeSeq;
        CompletableFuture<SackState> future = db.submit("load " + key, () -> storage.load(key.owner(), key.scope()))
                .thenApplyAsync(snapshot -> {
                    SackState state = new SackState(snapshot.contents(), snapshot.tiers());
                    // changes made after the read was queued: still pending, or written but not confirmed yet
                    pending.of(key).forEach(state::add);
                    unconfirmed.forEach((seq, write) -> {
                        if (seq > readAfter) {
                            for (SackStorage.Delta d : write.deltas()) {
                                if (d.owner().equals(key.owner()) && d.scope().equals(key.scope())) {
                                    state.add(d.itemId(), d.qty());
                                }
                            }
                        }
                    });
                    // only the scope the player is on now: a read for a profile they switched away from (or one
                    // that was moved or deleted meanwhile) must not come back as a stale copy
                    Player online = Bukkit.getPlayer(key.owner());
                    if (online != null && key.equals(keyFor(online))) {
                        states.put(key, state);
                    }
                    return state;
                }, db.mainThread());
        loading.put(key, future);
        future.whenCompleteAsync((state, error) -> {
            loading.remove(key, future);
            if (error != null) {
                loadFailedAt.put(key, System.currentTimeMillis());
            } else {
                loadFailedAt.remove(key);
            }
        }, db.mainThread());
        return future;
    }

    // pickups ask for a load on every matched item; after a failure, wait before asking the database again
    private void loadSoon(SackKey key) {
        Long failed = loadFailedAt.get(key);
        if (failed == null || System.currentTimeMillis() - failed > LOAD_RETRY_MILLIS) {
            load(key);
        }
    }

    public boolean pickupEnabled(Player player) {
        return pickup.getOrDefault(player.getUniqueId(), settings.pickupByDefault());
    }

    public void setPickup(Player player, boolean on) {
        UUID id = player.getUniqueId();
        pickup.put(id, on);
        db.submit("set pickup " + id, () -> {
            storage.setPickup(id, on);
            return null;
        });
    }

    /**
     * Puts up to {@code amount} of an item the player picked up into their sack. Returns how many went in;
     * the rest stays as it was. Never blocks: sacks not read yet take nothing this time.
     */
    /** Asks for the player to be saved after the next flush. For items the player dropped that a sack took. */
    public void saveAfterFlush(Player player) {
        saveDue.add(player.getUniqueId());
    }

    /** The scope an online player's sacks are in now, or null. */
    public String scopeOf(Player player) {
        SackKey key = keyFor(player);
        return key == null ? null : key.scope();
    }

    /**
     * Every scope a player's sacks may be in: the ones holding sacks already, plus "global" when sacks are not
     * per profile, plus every RoyalSkyblock profile of theirs when scopes are profile ids. Completes on the
     * main thread.
     */
    public CompletableFuture<java.util.SortedSet<String>> knownScopes(UUID owner) {
        boolean global = !perProfile();
        CompletableFuture<List<String>> profiles = scopes.byProfileId() ? skyblockProfiles(owner)
                : CompletableFuture.completedFuture(List.of());
        return scopesOf(owner).thenCombine(profiles, (stored, ids) -> {
            java.util.SortedSet<String> all = new java.util.TreeSet<>(stored);
            all.addAll(ids);
            if (global) {
                all.add(ScopeResolver.GLOBAL);
            }
            return all;
        }).thenApplyAsync(all -> all, db.mainThread());
    }

    // RoyalSkyblockApi.profilesOf, by reflection so RoyalSkyblock stays optional
    @SuppressWarnings("unchecked")
    private static CompletableFuture<List<String>> skyblockProfiles(UUID owner) {
        try {
            Object result = Class.forName("com.mystipixel.royalskyblock.api.RoyalSkyblockApi")
                    .getMethod("profilesOf", UUID.class).invoke(null, owner);
            return ((CompletableFuture<List<?>>) result).thenApply(list -> {
                List<String> ids = new ArrayList<>();
                for (Object info : list) {
                    try {
                        ids.add(String.valueOf(info.getClass().getMethod("id").invoke(info)));
                    } catch (ReflectiveOperationException e) {
                        // an unknown shape: leave it out
                    }
                }
                return ids;
            });
        } catch (ReflectiveOperationException | LinkageError | ClassCastException e) {
            return CompletableFuture.completedFuture(List.of());
        }
    }

    /** Called with a player's id just before this plugin puts items into their inventory. */
    public void onHanding(Consumer<UUID> listener) {
        this.handing = listener == null ? id -> { } : listener;
    }

    /** Whether auto-pickup is on for one sack: the player's main switch and that sack's. */
    public boolean sackPickup(Player player, String sackId) {
        Set<String> off = pickupOff.get(player.getUniqueId());
        return off == null || !off.contains("sack:" + sackId);
    }

    /** Whether auto-pickup is on for one item, apart from its sack's switch. */
    public boolean itemPickup(Player player, String itemId) {
        Set<String> off = pickupOff.get(player.getUniqueId());
        return off == null || !off.contains("item:" + itemId);
    }

    public void setSackPickup(Player player, String sackId, boolean on) {
        setPickupChoice(player, "sack:" + sackId, on);
    }

    public void setItemPickup(Player player, String itemId, boolean on) {
        setPickupChoice(player, "item:" + itemId, on);
    }

    private void setPickupChoice(Player player, String entry, boolean on) {
        UUID id = player.getUniqueId();
        Set<String> off = pickupOff.computeIfAbsent(id, k -> new HashSet<>());
        if (on) {
            off.remove(entry);
        } else {
            off.add(entry);
        }
        db.submit("pickup choice " + entry + " for " + id, () -> {
            storage.setPickupOff(id, entry, !on);
            return null;
        });
    }

    // the main switch, the sack's and the item's
    private boolean picksUp(Player player, SackDefinition sack, String itemId) {
        return pickupEnabled(player) && sackPickup(player, sack.id()) && itemPickup(player, itemId);
    }

    public int pickup(Player player, String itemId, int amount) {
        SackDefinition sack = registry.sackOf(itemId);
        if (sack == null || !picksUp(player, sack, itemId)) {
            return 0;
        }
        return deposit(player, itemId, amount, true);
    }

    /**
     * Whether a pickup of {@code itemId} would put at least one item into the player's sack right now. Warns
     * the player, as a pickup does, when that sack is full. Never blocks.
     */
    public boolean canTake(Player player, String itemId) {
        SackDefinition sack = registry.sackOf(itemId);
        if (sack == null || !sack.usableBy(player) || !picksUp(player, sack, itemId)) {
            return false;
        }
        SackKey key = keyFor(player);
        if (key == null) {
            return false;
        }
        SackState state = states.get(key);
        if (state == null) {
            loadSoon(key);
            return false;
        }
        if (state.room(sack, itemId) <= 0) {
            warnFull(player, sack, state);
            return false;
        }
        return true;
    }

    /** As {@link #pickup}, for other plugins, regardless of the player's pickup setting. */
    public int deposit(Player player, String itemId, int amount, boolean notify) {
        SackDefinition sack = registry.sackOf(itemId);
        if (sack == null || amount <= 0 || !sack.usableBy(player)) {
            return 0;
        }
        SackKey key = keyFor(player);
        if (key == null) {
            return 0;
        }
        SackState state = states.get(key);
        if (state == null) {
            loadSoon(key);
            return 0;
        }
        // compacting can free room, so a stack bigger than the room left may still go in whole; a sack already
        // full of the item compacts first
        if (state.room(sack, itemId) <= 0) {
            compact(player, key, state, itemId);
        }
        int accepted = 0;
        for (int round = 0; round < 4 && accepted < amount; round++) {
            long room = state.room(sack, itemId);
            if (room <= 0) {
                break;
            }
            int now = (int) Math.min(room, amount - accepted);
            state.add(itemId, now);
            pending.add(key, itemId, now);
            accepted += now;
            if (compact(player, key, state, itemId) == 0) {
                break;
            }
        }
        if (accepted == 0) {
            if (notify) {
                warnFull(player, sack, state);
            }
            return 0;
        }
        if (notify) {
            picked.merge(player.getUniqueId(), (long) accepted, Long::sum);
        }
        return accepted;
    }

    /** Whether the player lets the sack compact this item (on unless they turned it off). */
    public boolean compactOn(Player player, String itemId) {
        Set<String> off = pickupOff.get(player.getUniqueId());
        return off == null || !off.contains("compact:" + itemId);
    }

    public void setCompact(Player player, String itemId, boolean on) {
        setPickupChoice(player, "compact:" + itemId, on);
    }

    // turns full sets of an item into what its rule makes (and those on along a chain), as far as there is room
    // for the result. The state changes at once; the database does it in its own transaction, which only goes
    // through if the rows still hold what it uses up (a withdrawal still on its way, or another server, may have
    // taken some), and the state change is undone when it doesn't. Returns how many of itemId were used up.
    int compact(Player player, SackKey key, SackState state, String itemId) {
        long used = 0;
        List<SackStorage.Conversion> steps = new ArrayList<>();
        String from = itemId;
        for (int step = 0; step < 4 && from != null; step++) {
            SackDefinition.Compact rule = registry.compactOf(from);
            if (rule == null || !compactOn(player, from) || !matcher.known(rule.into())) {
                break;
            }
            SackDefinition target = registry.sackOf(rule.into());
            if (target == null || !target.usableBy(player)) {
                break;
            }
            long sets = Math.min(state.amount(from) / rule.amount(), state.room(target, rule.into()));
            if (sets <= 0) {
                break;
            }
            state.add(from, -sets * rule.amount());
            state.add(rule.into(), sets);
            steps.add(new SackStorage.Conversion(from, sets * rule.amount(), rule.into(), sets));
            if (step == 0) {
                used = sets * rule.amount();
            }
            from = rule.into();
        }
        if (steps.isEmpty()) {
            return 0;
        }
        // what came in first, so the rows hold it when the conversion runs (same database thread, in order)
        write(pending.drain(key));
        List<SackStorage.Conversion> done = List.copyOf(steps);
        db.submit("compact " + itemId + " for " + key, () -> storage.convert(key.owner(), key.scope(), done))
                .whenCompleteAsync((ok, error) -> {
                    if (error == null && ok) {
                        return;
                    }
                    SackState now = states.get(key);
                    if (now == null) {
                        return;
                    }
                    for (SackStorage.Conversion c : done) {
                        now.add(c.into(), -c.intoQty());
                        now.add(c.from(), c.fromQty());
                    }
                    // a take that landed while the items were set aside couldn't come off in full (an amount
                    // never goes below zero), so the sack is read again to show what it really holds
                    Player online = Bukkit.getPlayer(key.owner());
                    if (online != null && key.equals(keyFor(online)) && !closing) {
                        load(key);
                    }
                }, db.mainThread());
        return (int) Math.min(Integer.MAX_VALUE, used);
    }

    private void warnFull(Player player, SackDefinition sack, SackState state) {
        if (state.tier(sack) <= 0) {
            // not bought yet (a first size with a cost): it isn't full, and the menu shows how to unlock it
            return;
        }
        String marker = player.getUniqueId() + "/" + sack.id();
        long now = System.currentTimeMillis();
        Long last = fullWarned.get(marker);
        if (last != null && now - last < settings.fullWarnMillis()) {
            return;
        }
        fullWarned.put(marker, now);
        messages.send(player, "sack-full", Map.of("sack", sack.display()));
    }

    /** Writes everything pending and shows players what their sacks picked up since the last flush. */
    public void flush() {
        List<UUID> due = new ArrayList<>(saveDue);
        saveDue.clear();
        // the dropped items may sit in a write another action started (a withdrawal drains the player's
        // changes first), so the save waits for every write still in flight as well
        List<CompletableFuture<?>> writes = new ArrayList<>();
        if (!due.isEmpty()) {
            unconfirmed.values().forEach(u -> writes.add(u.result()));
        }
        writes.add(write(pending.drainAll()));
        CompletableFuture.allOf(writes.toArray(CompletableFuture[]::new)).whenCompleteAsync((ok, error) -> {
            if (error != null) {
                saveDue.addAll(due);
                return;
            }
            for (UUID id : due) {
                if (Bukkit.getPlayer(id) != null) {
                    skyblock.save(id);
                }
            }
        }, db.mainThread());
        if (settings.notifyActionBar()) {
            picked.forEach((id, qty) -> {
                Player player = Bukkit.getPlayer(id);
                if (player != null) {
                    String line = messages.format("pickup-actionbar", Map.of("amount", String.format("%,d", qty)));
                    if (!line.isBlank()) {
                        player.sendActionBar(Text.of(line));
                    }
                }
            });
        }
        picked.clear();
        long cutoff = System.currentTimeMillis() - settings.fullWarnMillis();
        fullWarned.values().removeIf(at -> at < cutoff);
    }

    private CompletableFuture<Void> write(List<SackStorage.Delta> deltas) {
        return write(deltas, true);
    }

    // changes that failed to write go where their key's sacks are now: a coop payout may have moved them meanwhile
    private List<SackStorage.Delta> whereNow(List<SackStorage.Delta> deltas) {
        List<SackStorage.Delta> out = new ArrayList<>(deltas.size());
        for (SackStorage.Delta d : deltas) {
            SackKey now = scopes.whereNow(new SackKey(d.owner(), d.scope()));
            out.add(now.owner().equals(d.owner()) && now.scope().equals(d.scope()) ? d
                    : new SackStorage.Delta(now.owner(), now.scope(), d.itemId(), d.qty()));
        }
        return out;
    }

    // split: after a failure, retry each player's changes on their own, so one bad row (an overflow, a
    // constraint) can't hold back everyone else's pickups until shutdown
    private CompletableFuture<Void> write(List<SackStorage.Delta> deltas, boolean split) {
        if (deltas.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        if (closing) {
            pending.restore(whereNow(deltas));
            return CompletableFuture.completedFuture(null);
        }
        long seq = ++writeSeq;
        CompletableFuture<Void> result = db.submit("write " + deltas.size() + " sack changes", () -> {
            storage.apply(deltas);
            return null;
        });
        unconfirmed.put(seq, new Unconfirmed(deltas, result));
        return result.whenCompleteAsync((ok, error) -> {
            unconfirmed.remove(seq);
            if (error == null) {
                return;
            }
            Map<SackKey, List<SackStorage.Delta>> byKey = new LinkedHashMap<>();
            for (SackStorage.Delta d : deltas) {
                byKey.computeIfAbsent(new SackKey(d.owner(), d.scope()), k -> new ArrayList<>()).add(d);
            }
            if (split && byKey.size() > 1 && !closing && dataError(error)) {
                log.log(Level.WARNING, "Could not write " + deltas.size() + " sack changes; retrying each player's on their own", error);
                byKey.values().forEach(one -> write(one, false));
                return;
            }
            if (split) {
                log.log(Level.WARNING, "Could not write " + deltas.size() + " sack changes; retrying with the next flush", error);
            } else {
                // the batch's stack trace is already logged
                log.warning("Could not write " + deltas.size() + " sack changes for " + byKey.keySet()
                        + "; retrying with the next flush: " + error);
            }
            pending.restore(whereNow(deltas));
        }, db.mainThread()).thenApply(ok -> null);
    }

    // a problem with the values written (SQLSTATE class 22 data, 23 integrity), not with the connection: worth
    // retrying player by player, where an outage would only fail once per player
    static boolean dataError(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof SQLDataException || t instanceof SQLIntegrityConstraintViolationException) {
                return true;
            }
            if (t instanceof SQLException sql && sql.getSQLState() != null
                    && (sql.getSQLState().startsWith("22") || sql.getSQLState().startsWith("23"))) {
                return true;
            }
        }
        return false;
    }

    /** Takes a stack, or as much as fits, of {@code itemId} out of the player's sack into their inventory. */
    public void withdraw(Player player, String itemId, Withdraw mode, Runnable refresh) {
        SackKey key = keyFor(player);
        SackState state = key == null ? null : states.get(key);
        if (state == null) {
            messages.send(player, key == null ? whyNot(player) : "loading");
            return;
        }
        SackDefinition owner = registry.sackOf(itemId);
        if (owner != null && !owner.usableBy(player)) {
            messages.send(player, "sack-locked", Map.of("sack", owner.display()));
            return;
        }
        long stored = state.amount(itemId);
        if (stored <= 0) {
            messages.send(player, "empty");
            return;
        }
        ItemStack sample = matcher.create(itemId, 1);
        if (sample == null) {
            messages.send(player, "unknown-item");
            return;
        }
        int space = space(player.getInventory(), sample);
        long want = Math.min(stored, mode == Withdraw.STACK ? Math.min(space, sample.getMaxStackSize()) : space);
        if (want <= 0) {
            messages.send(player, "inventory-full");
            return;
        }
        UUID id = player.getUniqueId();
        if (!busy.tryEnter(id)) {
            messages.send(player, "busy");
            return;
        }
        write(pending.drain(key));
        String withdrawal = "withdraw " + want + " " + itemId + " for " + key;
        track(db.submit(withdrawal, () -> storage.withdraw(key.owner(), key.scope(), itemId, want)), null,
                withdrawal + " (" + player.getName() + ")", (taken, error) -> {
            busy.exit(id);
            if (error != null) {
                messages.send(player, "failed");
                return;
            }
            if (!taken) {
                messages.send(player, "changed");
                load(key).thenRun(refresh);
                return;
            }
            SackState current = states.get(key);
            if (current != null) {
                current.add(itemId, -want);
            }
            hand(player, key, itemId, want);
            log(key, player.getName(), "withdraw", itemId, want);
            refresh.run();
        });
    }

    // runs finish on the main thread when the database answers, or from shutdown() if the plugin is disabled first
    private void track(CompletableFuture<Boolean> result, Callable<Boolean> landed, String what,
                       BiConsumer<Boolean, Throwable> finish) {
        long seq = ++finishSeq;
        finishing.put(seq, new Finisher(result, finish, landed, what));
        result.whenCompleteAsync((value, error) -> {
            Finisher f = finishing.remove(seq);
            if (f != null) {
                f.finish().accept(value, error);
            }
        }, db.mainThread());
    }

    // gives items the database already took out; whatever can't be given goes back into the sack
    private void hand(Player clicked, SackKey key, String itemId, long qty) {
        Player player = live(clicked);
        if (player == null || !key.equals(keyFor(player))) {
            returnToSack(key, itemId, qty);
            return;
        }
        long left = qty;
        long overflow = 0;
        while (left > 0) {
            ItemStack stack = matcher.create(itemId, (int) Math.min(left, Integer.MAX_VALUE));
            if (stack == null) {
                // removed from the config by a reload meanwhile
                overflow += left;
                break;
            }
            left -= stack.getAmount();
            handing.accept(player.getUniqueId());
            for (ItemStack rest : player.getInventory().addItem(stack).values()) {
                overflow += rest.getAmount();
            }
        }
        if (overflow > 0) {
            returnToSack(key, itemId, overflow);
        }
        long given = qty - overflow;
        if (given > 0) {
            skyblock.save(player.getUniqueId());
            messages.send(player, "withdrew", Map.of("amount", String.format("%,d", given),
                    "item", matcher.displayName(itemId)));
        }
    }

    /**
     * The player's current, connected and living object, or null. A database answer can arrive after a relog:
     * the old object then still reports isOnline() (it looks the player up by UUID) but its inventory is gone.
     */
    private static Player live(Player player) {
        Player now = Bukkit.getPlayer(player.getUniqueId());
        return now == null || !now.isConnected() || now.isDead() ? null : now;
    }

    // a late return goes where the key's sacks are now: a coop payout may have moved them meanwhile
    private void returnToSack(SackKey late, String itemId, long qty) {
        SackKey key = scopes.whereNow(late);
        SackState state = states.get(key);
        if (state != null) {
            state.add(itemId, qty);
        }
        pending.add(key, itemId, qty);
    }

    /** Buys the next tier of a sack with coins and items from the player's inventory. */
    public void upgrade(Player player, String sackId, Runnable refresh) {
        SackDefinition sack = registry.get(sackId);
        SackKey key = keyFor(player);
        SackState state = key == null ? null : states.get(key);
        if (sack == null || state == null) {
            messages.send(player, key == null ? whyNot(player) : "loading");
            return;
        }
        if (!sack.usableBy(player)) {
            messages.send(player, "sack-locked", Map.of("sack", sack.display()));
            return;
        }
        int stored = state.storedTier(sackId);
        int current = sack.effectiveTier(stored);
        SackDefinition.Tier next = sack.next(current);
        if (next == null) {
            messages.send(player, "sack-maxed");
            return;
        }
        if (next.coins() > 0 && !vault.isReady()) {
            messages.send(player, "economy-missing");
            return;
        }
        if (next.coins() > 0 && !vault.has(player, next.coins())) {
            messages.send(player, "need-coins", Map.of("cost", vault.format(next.coins())));
            return;
        }
        boolean fromSacks = settings.payFromSacks();
        for (SackDefinition.ItemCost cost : next.items()) {
            long have = matcher.count(player, cost.itemId()) + (fromSacks ? Math.max(0, state.amount(cost.itemId())) : 0);
            if (have < cost.amount()) {
                messages.send(player, fromSacks ? "need-items-sack" : "need-items", Map.of(
                        "amount", String.valueOf(cost.amount()), "item", matcher.displayName(cost.itemId()),
                        "have", String.format("%,d", have)));
                return;
            }
        }
        UUID id = player.getUniqueId();
        if (!busy.tryEnter(id)) {
            messages.send(player, "busy");
            return;
        }
        // the inventory pays first; the rest comes out of the sacks in the upgrade's own transaction
        List<ItemStack> taken = new ArrayList<>();
        Map<String, Long> fromSack = new LinkedHashMap<>();
        for (SackDefinition.ItemCost cost : next.items()) {
            int inInventory = Math.min(cost.amount(), matcher.count(player, cost.itemId()));
            taken.addAll(matcher.take(player, cost.itemId(), inInventory));
            if (cost.amount() > inInventory) {
                fromSack.put(cost.itemId(), (long) (cost.amount() - inInventory));
            }
        }
        if (!fromSack.isEmpty()) {
            // the database must hold what the state shows before it is taken from
            write(pending.drain(key));
        }
        // the economy the coins came from, so a refund goes back there
        Economy paidWith = next.coins() > 0 ? vault.take(player, next.coins()) : null;
        if (next.coins() > 0 && paidWith == null) {
            giveBack(player, key, taken);
            busy.exit(id);
            messages.send(player, "need-coins", Map.of("cost", vault.format(next.coins())));
            return;
        }
        if (paidWith != null) {
            econGuard.upgradePaid(player, profileOf(key), sackId, next.coins());
        }
        int target = current + 1;
        String upgrade = "upgrade " + sackId + " to " + target + " for " + key;
        String owed = (paidWith != null ? next.coins() + " coins" : "no coins") + (taken.isEmpty() ? "" : " and " + taken)
                + (fromSack.isEmpty() ? "" : ", from the sack " + fromSack);
        Map<String, Long> sackCost = Map.copyOf(fromSack);
        track(db.submit(upgrade, () -> storage.upgrade(key.owner(), key.scope(), sackId, stored, target, sackCost)),
                () -> {
                    Integer found = storage.load(key.owner(), key.scope()).tiers().get(sackId);
                    int tier = found == null ? 0 : found;
                    // anything but the old or the new size (a move meanwhile) can't be told apart
                    return tier == target ? Boolean.TRUE : tier == stored ? Boolean.FALSE : null;
                },
                upgrade + " (" + player.getName() + ", paid " + owed + ")", (ok, error) -> {
            busy.exit(id);
            if (error == null && ok) {
                SackState now = states.get(key);
                if (now != null) {
                    now.setTier(sackId, target);
                    sackCost.forEach((itemId, qty) -> now.add(itemId, -qty));
                }
                if (!taken.isEmpty()) {
                    // the items left the inventory for good now: saved, so a crash doesn't restore them
                    skyblock.save(id);
                }
                log(key, player.getName(), "upgrade", sackId, target);
                sackCost.forEach((itemId, qty) -> log(key, player.getName(), "upgrade-paid", itemId, qty));
                messages.send(player, "upgraded", Map.of("sack", sack.display(),
                        "tier", next.display(), "capacity", String.format("%,d", next.capacity())));
                if (!sackCost.isEmpty()) {
                    List<String> parts = new ArrayList<>();
                    sackCost.forEach((itemId, qty) -> parts.add(qty + "x " + matcher.displayName(itemId)));
                    messages.send(player, "upgrade-from-sack", Map.of("items", String.join(", ", parts)));
                }
                refresh.run();
                return;
            }
            if (paidWith != null) {
                Player now = live(player);
                // without profiles there is one purse per player: refund it at once, online or not
                if (!scopes.byProfileId() || now != null && key.equals(keyFor(now))) {
                    refundCoins(paidWith, player, key, next.coins(), sackId);
                } else {
                    // the coins came from the profile that paid: owed to it, paid when the player is back on it
                    owe(key, next.coins(), player.getName(), sackId);
                }
            }
            giveBack(player, key, taken);
            messages.send(player, error == null ? "changed" : "failed");
            load(key).thenRun(refresh);
        });
    }

    private void refundCoins(Economy paidWith, Player player, SackKey key, double coins, String sackId) {
        String failure;
        try {
            failure = vault.refund(paidWith, player, coins) ? null : "the economy refused the deposit";
        } catch (RuntimeException | LinkageError e) {
            // an economy that throws (or was disabled at shutdown) must not stop the item refund below
            failure = e.toString();
        }
        if (failure != null) {
            log.severe("Could not refund " + coins + " coins to " + player.getName() + " (" + player.getUniqueId()
                    + ") through " + paidWith.getName() + " after a failed " + sackId + " upgrade (" + failure
                    + "); pay them back by hand.");
        } else {
            econGuard.upgradeRefunded(player, profileOf(key), sackId, coins);
        }
    }

    // refunds items taken for a failed purchase into the inventory they came from, or else into the paying
    // profile's sack; only items no sack holds can't be returned, and those are logged for an admin
    private void giveBack(Player clicked, SackKey key, List<ItemStack> items) {
        if (items.isEmpty()) {
            return;
        }
        Player now = Bukkit.getPlayer(clicked.getUniqueId());
        if (now != null && now.isConnected() && now.isDead() && key.equals(keyFor(now))) {
            // died while the database worked: items added now would be lost on respawn, so wait for it
            heldRefunds.computeIfAbsent(now.getUniqueId(), id -> new HeldRefund(key, new ArrayList<>())).items().addAll(items);
            return;
        }
        Player player = live(clicked);
        if (player != null && key.equals(keyFor(player))) {
            handing.accept(player.getUniqueId());
            for (ItemStack rest : player.getInventory().addItem(items.toArray(new ItemStack[0])).values()) {
                player.getWorld().dropItemNaturally(player.getLocation(), rest);
            }
            skyblock.save(player.getUniqueId());
            return;
        }
        for (ItemStack item : items) {
            String itemId = matcher.idOf(item);
            if (itemId != null && registry.sackOf(itemId) != null) {
                returnToSack(key, itemId, item.getAmount());
            } else {
                log.severe("Could not refund " + item + " to " + clicked.getName() + " (" + key.scope()
                        + "): they left or switched profile before the sack upgrade failed.");
            }
        }
    }

    /** Gives a refund held back while the player was dead. For PlayerPostRespawnEvent. */
    public void respawned(Player player) {
        HeldRefund held = heldRefunds.remove(player.getUniqueId());
        if (held != null) {
            giveBack(player, held.key(), held.items());
        }
    }

    // a held refund whose player leaves before respawning goes into the sack where it can
    private void releaseHeld(UUID id, String name) {
        HeldRefund held = heldRefunds.remove(id);
        if (held == null) {
            return;
        }
        for (ItemStack item : held.items()) {
            String itemId = matcher.idOf(item);
            if (itemId != null && registry.sackOf(itemId) != null) {
                returnToSack(held.key(), itemId, item.getAmount());
            } else {
                log.severe("Could not refund " + item + " to " + name + " (" + held.key().scope()
                        + "): they left while dead before a failed sack upgrade was refunded.");
            }
        }
    }

    /** Whether sacks are scoped by RoyalSkyblock profile id. */
    public boolean perProfile() {
        return scopes.byProfileId();
    }

    /** Whether a withdrawal or upgrade of the player's is waiting on the database. */
    public boolean busy(UUID player) {
        return busy.isBusy(player);
    }

    /** The message for a player who has no sacks to use right now. */
    public String whyNot(Player player) {
        return scopes.whyNot(player);
    }

    /**
     * The profile helper says the key's sacks may be used now (a join, a switch, or after a move changed them):
     * writes and forgets the player's other keys, reads this one again even when it is in memory, and pays coins
     * owed to it.
     */
    public void profileLoaded(SackKey key) {
        UUID id = key.owner();
        // a profile switch can swap the whole inventory; that's not something given to the player
        handing.accept(id);
        List<SackKey> old = new ArrayList<>();
        for (SackKey other : states.keySet()) {
            if (other.owner().equals(id)) {
                old.add(other);
            }
        }
        for (SackKey other : old) {
            write(pending.drain(other));
            states.remove(other);
        }
        Player player = Bukkit.getPlayer(id);
        if (player != null && key.equals(keyFor(player))) {
            load(key);
            payOwed(player, key);
        }
    }

    /** The key's sacks are about to be moved or deleted: writes what is pending and drops the copy. */
    public void forget(SackKey key) {
        write(pending.drain(key));
        states.remove(key);
    }

    private void owe(SackKey paidFrom, double coins, String name, String sackId) {
        SackKey key = scopes.whereNow(paidFrom);
        if (closing) {
            // the database thread has stopped: note it here, at shutdown, rather than drop it
            try {
                storage.addOwed(key.owner(), key.scope(), coins);
                log.info("A failed " + sackId + " upgrade owes " + coins + " coins to " + name + " (" + key
                        + "); paid when they are back on that profile.");
            } catch (SQLException e) {
                log.log(Level.SEVERE, "Could not note " + coins + " coins owed to " + name + " (" + key + ") after a"
                        + " failed " + sackId + " upgrade; pay them back by hand.", e);
            }
            return;
        }
        db.submit("owe " + coins + " coins to " + key, () -> {
            storage.addOwed(key.owner(), key.scope(), coins);
            return null;
        }).whenCompleteAsync((ok, error) -> {
            if (error != null) {
                log.log(Level.SEVERE, "Could not note " + coins + " coins owed to " + name + " (" + key + ") after a"
                        + " failed " + sackId + " upgrade; pay them back by hand.", error);
            } else {
                log.info("A failed " + sackId + " upgrade owes " + coins + " coins to " + name + " (" + key
                        + "); paid when they are back on that profile.");
            }
        }, db.mainThread());
    }

    private void payOwed(Player player, SackKey key) {
        if (!vault.isReady()) {
            return;
        }
        java.util.concurrent.atomic.AtomicReference<Double> taken = new java.util.concurrent.atomic.AtomicReference<>(0.0);
        CompletableFuture<Boolean> took = db.submit("coins owed to " + key, () -> {
            double owed = storage.takeOwed(key.owner(), key.scope());
            if (owed > 0) {
                // in the console before it is paid, so a crash in between can be put right by hand
                log.info("Paying " + owed + " coins owed to " + player.getName() + " (" + key + ").");
            }
            taken.set(owed);
            return owed > 0;
        });
        // tracked, so a stop before the result arrives still pays (or owes again) instead of dropping it
        track(took, null, "paying coins owed to " + player.getName() + " (" + key + ")", (any, error) -> {
                    double coins = taken.get();
                    if (error != null || !Boolean.TRUE.equals(any) || coins <= 0) {
                        return;
                    }
                    Player now = live(player);
                    boolean paid = false;
                    if (now != null && key.equals(keyFor(now))) {
                        try {
                            paid = vault.deposit(now, coins);
                        } catch (RuntimeException | LinkageError e) {
                            paid = false;
                        }
                    }
                    if (paid) {
                        econGuard.upgradeRefunded(now, profileOf(key), "owed", coins);
                        messages.send(now, "refund-owed", Map.of("amount", vault.format(coins)));
                    } else {
                        owe(key, coins, player.getName(), "earlier");
                    }
                });
    }

    /**
     * Moves every stack in the player's main inventory that a sack holds (only {@code sackId}'s items when
     * given) into the sack, as far as there is room. Written to the database at once, and the player saved once
     * that is done, so a crash between the two can't lose the items.
     */
    public void insert(Player player, String sackId, Runnable refresh) {
        SackKey key = keyFor(player);
        SackState state = key == null ? null : states.get(key);
        if (state == null) {
            messages.send(player, key == null ? whyNot(player) : "loading");
            return;
        }
        PlayerInventory inventory = player.getInventory();
        ItemStack[] contents = inventory.getStorageContents();
        long moved = 0;
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack stack = contents[slot];
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            String itemId = matcher.idOf(stack);
            SackDefinition sack = itemId == null ? null : registry.sackOf(itemId);
            if (sack == null || (sackId != null && !sack.id().equals(sackId))) {
                continue;
            }
            int stored = deposit(player, itemId, stack.getAmount(), false);
            if (stored <= 0) {
                continue;
            }
            moved += stored;
            if (stored >= stack.getAmount()) {
                contents[slot] = null;
            } else {
                stack.setAmount(stack.getAmount() - stored);
            }
        }
        if (moved == 0) {
            messages.send(player, "nothing-to-insert");
            return;
        }
        inventory.setStorageContents(contents);
        UUID id = player.getUniqueId();
        // saved only once the sack has them: if the write fails, a crash rolls the inventory back instead
        write(pending.drain(key)).whenComplete((ok, error) -> {
            if (error == null) {
                skyblock.save(id);
            }
        });
        messages.send(player, "inserted", Map.of("amount", String.format("%,d", moved)));
        refresh.run();
    }

    /**
     * Sells what the player's sacks hold (only {@code sackId}'s items when given) on RoyalBazaar. The Bazaar
     * checks and prices everything and calls back to take the items out of the sack, or to give them back.
     */
    public void sell(Player player, String sackId, BazaarHook bazaar, Runnable refresh) {
        if (!bazaar.available()) {
            messages.send(player, "bazaar-missing");
            return;
        }
        SackKey key = keyFor(player);
        SackState state = key == null ? null : states.get(key);
        if (state == null) {
            messages.send(player, key == null ? whyNot(player) : "loading");
            return;
        }
        // listing id -> sack item id, so the callbacks know which row to change
        Map<String, String> itemOf = new LinkedHashMap<>();
        Map<String, Long> amounts = new LinkedHashMap<>();
        for (SackDefinition sack : registry.all()) {
            if ((sackId != null && !sack.id().equals(sackId)) || !sack.usableBy(player)) {
                continue;
            }
            for (String itemId : sack.items()) {
                long stored = state.amount(itemId);
                ItemStack sample = stored > 0 ? matcher.create(itemId, 1) : null;
                String listing = sample == null ? null : bazaar.idOf(sample);
                if (listing != null && itemOf.putIfAbsent(listing, itemId) == null) {
                    amounts.put(listing, stored);
                }
            }
        }
        if (amounts.isEmpty()) {
            messages.send(player, "nothing-to-sell");
            return;
        }
        UUID id = player.getUniqueId();
        if (!busy.tryEnter(id)) {
            messages.send(player, "busy");
            return;
        }
        write(pending.drain(key));
        CompletableFuture<BazaarHook.Sold> sale;
        try {
            sale = bazaar.sellAll(player, amounts, (listing, qty) -> stillOn(id, key) ? takeForSale(key, itemOf.get(listing), qty)
                            : CompletableFuture.completedFuture(false),
                    (listing, qty) -> giveBackFromSale(key, itemOf.get(listing), qty));
        } catch (RuntimeException | LinkageError e) {
            sale = CompletableFuture.failedFuture(e);
        }
        if (sale == null) {
            busy.exit(id);
            messages.send(player, "bazaar-missing");
            return;
        }
        // a Bazaar disabled mid-sale never answers: don't leave the player busy until a restart
        sale.orTimeout(SALE_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS).whenCompleteAsync((sold, error) -> {
            busy.exit(id);
            Player live = Bukkit.getPlayer(id);
            if (live == null) {
                return;
            }
            if (error != null) {
                log.log(Level.WARNING, "Selling sacks on the Bazaar failed for " + live.getName(), error);
                messages.send(live, "failed");
            } else if (sold.items() > 0) {
                messages.send(live, "sold", Map.of("amount", String.format("%,d", sold.amount()),
                        "total", vault.format(sold.total()), "skipped", String.valueOf(sold.skippedIds().size())));
                if (!sold.skippedIds().isEmpty()) {
                    messages.send(live, "sold-skipped", Map.of("skipped", String.valueOf(sold.skippedIds().size())));
                }
            } else if (sold.message() != null && !sold.message().isBlank()) {
                live.sendMessage(Text.of(sold.message()));
            } else if (!sold.skippedIds().isEmpty()) {
                messages.send(live, "nothing-to-sell");
            }
            refresh.run();
        }, db.mainThread());
    }

    /** How many more of {@code itemId} fit in the player's current sack, or -1 when not known. */
    public long room(Player player, String itemId) {
        SackDefinition sack = registry.sackOf(itemId);
        SackKey key = sack == null ? null : keyFor(player);
        SackState state = key == null ? null : states.get(key);
        return state == null || !sack.usableBy(player) ? -1 : state.room(sack, itemId);
    }

    /** For other plugins: takes exactly {@code qty} out of {@code key}'s sack, or nothing; answers on the main thread. */
    public CompletableFuture<Boolean> takeFor(SackKey key, String itemId, long qty) {
        return takeDirect(key, itemId, qty).thenApplyAsync(ok -> ok, db.mainThread());
    }

    /** As {@link #takeFor}, but answers on the database thread, so also while the server stops. */
    public CompletableFuture<Boolean> takeDirect(SackKey key, String itemId, long qty) {
        return registry.sackOf(itemId) == null ? CompletableFuture.completedFuture(false) : takeForSale(key, itemId, qty);
    }

    /** For other plugins: puts back what {@link #takeFor} took, into the same key, ignoring capacity, online or not. */
    public void putBack(SackKey key, String itemId, long qty) {
        giveBackFromSale(key, itemId, qty);
    }

    // the Bazaar's take: out of the database first, all or nothing, then out of this server's view
    private CompletableFuture<Boolean> takeForSale(SackKey key, String itemId, long qty) {
        if (itemId == null || qty <= 0 || closing) {
            return CompletableFuture.completedFuture(false);
        }
        write(pending.drain(key));
        CompletableFuture<Boolean> taken = db.submit("sell " + qty + " " + itemId + " for " + key,
                () -> storage.withdraw(key.owner(), key.scope(), itemId, qty));
        // this server's view follows on the main thread; the answer itself goes out straight from the database
        // thread, so it still arrives (and the Bazaar pays or gives back) if RoyalSacks is disabled meanwhile
        taken.thenAcceptAsync(ok -> {
            SackState state = states.get(key);
            if (ok && state != null) {
                state.add(itemId, -qty);
            }
            if (ok) {
                log(key, "Bazaar", "sold", itemId, qty);
            }
        }, db.mainThread());
        return taken;
    }

    // a sale only goes on while the seller is online and still on the profile it started on
    private boolean stillOn(UUID id, SackKey key) {
        Player now = Bukkit.getPlayer(id);
        return now != null && key.equals(keyFor(now));
    }

    // the Bazaar's give-back after a failed sale: into the same sack, online or not
    private void giveBackFromSale(SackKey key, String itemId, long qty) {
        if (itemId == null || qty <= 0) {
            return;
        }
        if (closing) {
            SackKey now = scopes.whereNow(key);
            try {
                storage.apply(List.of(new SackStorage.Delta(now.owner(), now.scope(), itemId, qty)));
            } catch (SQLException e) {
                log.log(Level.SEVERE, "Could not give " + qty + " " + itemId + " back to " + key
                        + " after a failed Bazaar sale at shutdown; add them by hand.", e);
            }
            return;
        }
        returnToSack(key, itemId, qty);
    }

    // the RoyalSkyblock profile a key is for, as EconGuard stores it: null when sacks are per player
    private String profileOf(SackKey key) {
        return key != null && scopes.byProfileId() ? key.scope() : null;
    }

    /** Writes one change-log line; best effort, a failure is only logged. */
    public void log(SackKey key, String actor, String action, String itemId, long qty) {
        if (closing) {
            // the database thread is gone; the stop's own lines say what happened
            return;
        }
        db.submit("log " + action + " for " + key, () -> {
            storage.log(key.owner(), key.scope(), actor, action, itemId, qty);
            return null;
        });
    }

    /** Deletes change-log lines older than {@code days} days, on the database thread. */
    public void pruneLog(int days) {
        long before = System.currentTimeMillis() - Duration.ofDays(Math.max(1, days)).toMillis();
        db.submit("prune sack log", () -> {
            int gone = storage.pruneLog(before);
            if (gone > 0) {
                log.info("Deleted " + gone + " sack log lines older than " + days + " days.");
            }
            return null;
        });
    }

    /** The newest change-log lines of an owner. Completes on the main thread. */
    public CompletableFuture<List<SackStorage.LogLine>> logOf(UUID owner, int offset, int limit) {
        return db.submit("read log of " + owner, () -> storage.logOf(owner, offset, limit))
                .thenApplyAsync(lines -> lines, db.mainThread());
    }

    /** The scopes an owner has sacks in, from the database. Completes on the main thread. */
    public CompletableFuture<List<String>> scopesOf(UUID owner) {
        return db.submit("scopes of " + owner, () -> storage.scopesOf(owner)).thenApplyAsync(s -> s, db.mainThread());
    }

    /**
     * Admin: what a key's sacks hold, from this server's state when it is loaded here, else from the database.
     * Works for offline players. Completes on the main thread.
     */
    public CompletableFuture<SackStorage.Snapshot> view(SackKey key) {
        SackState loaded = states.get(key);
        if (loaded != null) {
            return CompletableFuture.completedFuture(new SackStorage.Snapshot(loaded.contents(), loaded.tiers()));
        }
        write(pending.drain(key));
        return db.submit("admin view " + key, () -> storage.load(key.owner(), key.scope()))
                .thenApplyAsync(snapshot -> snapshot, db.mainThread());
    }

    /** Admin: puts items into any key's sacks, online or not, ignoring capacity. */
    public boolean give(SackKey key, String itemId, long qty, String actor) {
        if (registry.sackOf(itemId) == null) {
            return false;
        }
        returnToSack(key, itemId, qty);
        log(key, actor, "admin-give", itemId, qty);
        return true;
    }

    /** Admin: takes items out of any key's sacks, online or not. Reports through {@code done} on the main thread. */
    public void take(SackKey key, String itemId, long qty, String actor, Consumer<Boolean> done) {
        write(pending.drain(key));
        db.submit("admin take " + qty + " " + itemId + " from " + key, () -> storage.withdraw(key.owner(), key.scope(), itemId, qty))
                .whenCompleteAsync((ok, error) -> {
                    boolean taken = error == null && ok;
                    SackState state = states.get(key);
                    if (taken && state != null) {
                        state.add(itemId, -qty);
                    }
                    if (taken) {
                        log(key, actor, "admin-take", itemId, qty);
                    }
                    done.accept(taken);
                }, db.mainThread());
    }

    /**
     * Admin: empties the given items (null: every item stored, listed or not) out of a key's sacks (sizes
     * stay), online or not. Reports how many items
     * were removed, or -1 when it failed or the owner was busy, through {@code done} on the main thread.
     */
    public void reset(SackKey key, List<String> items, String actor, Consumer<Long> done) {
        if (!busy.tryEnter(key.owner())) {
            done.accept(-1L);
            return;
        }
        write(pending.drain(key));
        List<String> which = items == null ? null : List.copyOf(items);
        db.submit("admin reset " + (which == null ? "all" : which.size()) + " items of " + key,
                        () -> which == null ? storage.clearAll(key.owner(), key.scope())
                                : storage.clear(key.owner(), key.scope(), which))
                .whenCompleteAsync((removed, error) -> {
                    busy.exit(key.owner());
                    if (error != null) {
                        done.accept(-1L);
                        return;
                    }
                    SackState state = states.get(key);
                    long total = 0;
                    for (Map.Entry<String, Long> e : removed.entrySet()) {
                        // pickups since the drain stay: only what the database held is taken off
                        if (state != null) {
                            state.add(e.getKey(), -e.getValue());
                        }
                        total += e.getValue();
                        log(key, actor, "admin-reset", e.getKey(), e.getValue());
                    }
                    done.accept(total);
                }, db.mainThread());
    }

    /** Admin: puts items into an online player's current sack, ignoring capacity. */
    public boolean give(Player player, String itemId, long qty) {
        SackKey key = keyFor(player);
        if (key == null || registry.sackOf(itemId) == null) {
            return false;
        }
        returnToSack(key, itemId, qty);
        return true;
    }

    /** Admin: takes items out of an online player's current sack. Reports through {@code done} on the main thread. */
    public void take(Player player, String itemId, long qty, Consumer<Boolean> done) {
        SackKey key = keyFor(player);
        if (key == null) {
            done.accept(false);
            return;
        }
        write(pending.drain(key));
        db.submit("admin take " + qty + " " + itemId + " from " + key, () -> storage.withdraw(key.owner(), key.scope(), itemId, qty))
                .whenCompleteAsync((ok, error) -> {
                    boolean taken = error == null && ok;
                    SackState state = states.get(key);
                    if (taken && state != null) {
                        state.add(itemId, -qty);
                    }
                    done.accept(taken);
                }, db.mainThread());
    }

    /**
     * Writes everything pending, drains the database thread, then finishes withdrawals and upgrades whose
     * main-thread callback the disabled plugin can no longer run. For onDisable, on the main thread.
     */
    public void shutdown(Duration timeout) {
        write(pending.drainAll());
        db.shutdown(timeout);
        closing = true;
        List<Finisher> left = new ArrayList<>(finishing.values());
        finishing.clear();
        long deadline = System.nanoTime() + stuckWait.toNanos();
        for (Finisher f : left) {
            finishAtShutdown(f, deadline);
        }
        for (UUID id : new ArrayList<>(heldRefunds.keySet())) {
            Player player = Bukkit.getPlayer(id);
            releaseHeld(id, player == null ? id.toString() : player.getName());
        }
        // items handed back by the finishers above, and writes that failed or were cancelled by the drain
        List<SackStorage.Delta> rest = pending.drainAll();
        for (Unconfirmed write : unconfirmed.values()) {
            if (write.result().isCompletedExceptionally()) {
                rest.addAll(whereNow(write.deltas()));
            }
        }
        unconfirmed.clear();
        if (!rest.isEmpty()) {
            try {
                storage.apply(rest);
            } catch (SQLException e) {
                log.log(Level.SEVERE, "Could not write sack changes at shutdown; these are lost: " + rest, e);
            }
        }
    }

    // a write that never ran is undone (refund, nothing handed out); one that was running when the database thread
    // was stopped may still have been saved, so it is only undone once the database shows it wasn't, and when that
    // can't be told it is logged for staff instead of refunded
    private void finishAtShutdown(Finisher f, long deadline) {
        CompletableFuture<Boolean> result = f.result();
        if (!result.isDone()) {
            try {
                result.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException | CancellationException | TimeoutException e) {
                // looked at below
            }
        }
        if (result.isDone() && !result.isCompletedExceptionally()) {
            f.finish().accept(result.join(), null);
            return;
        }
        if (result.isCancelled()) {
            f.finish().accept(null, new IllegalStateException("not run before shutdown"));
            return;
        }
        // the write may still finish while the database is read: only a result known before the read counts
        boolean doneBeforeCheck = result.isDone();
        Boolean landed = null;
        if (f.landed() != null) {
            // bounded: with SQLite the stuck write may hold the only connection
            CompletableFuture<Boolean> check = CompletableFuture.supplyAsync(() -> {
                try {
                    return f.landed().call();
                } catch (Exception e) {
                    throw new CompletionException(e);
                }
            });
            try {
                landed = check.get(LANDED_CHECK.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException | TimeoutException e) {
                log.log(Level.WARNING, "Could not check whether " + f.what() + " was saved", e);
            }
        }
        if (Boolean.TRUE.equals(landed)) {
            f.finish().accept(true, null);
            return;
        }
        if (!doneBeforeCheck && result.isDone() && !result.isCompletedExceptionally()) {
            f.finish().accept(result.join(), null);
            return;
        }
        if (doneBeforeCheck && Boolean.FALSE.equals(landed)) {
            f.finish().accept(null, new IllegalStateException("failed before shutdown"));
            return;
        }
        log.severe("The server stopped while the database was still busy with: " + f.what() + ". It can't be told"
                + " whether it was saved, so nothing was refunded or handed out. Check this sack after the restart"
                + " and settle it by hand.");
    }

    static int space(PlayerInventory inventory, ItemStack sample) {
        int max = sample.getMaxStackSize();
        int free = 0;
        for (ItemStack stack : inventory.getStorageContents()) {
            if (stack == null || stack.getType().isAir()) {
                free += max;
            } else if (stack.isSimilar(sample)) {
                free += Math.max(0, max - stack.getAmount());
            }
        }
        return free;
    }
}

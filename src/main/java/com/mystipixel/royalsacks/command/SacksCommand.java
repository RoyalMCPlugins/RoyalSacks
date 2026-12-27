package com.mystipixel.royalsacks.command;

import com.mystipixel.royalsacks.RoyalSacksPlugin;
import com.mystipixel.royalsacks.gui.SackMenu;
import com.mystipixel.royalsacks.message.MessageManager;
import com.mystipixel.royalsacks.sack.SackDefinition;
import com.mystipixel.royalsacks.sack.SackKey;
import com.mystipixel.royalsacks.sack.SackRegistry;
import com.mystipixel.royalsacks.sack.SackService;
import com.mystipixel.royalsacks.sack.SackState;
import com.mystipixel.royalsacks.scope.ScopeResolver;
import com.mystipixel.royalsacks.storage.SackStorage;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * {@code /sacks [pickup [sack|item] [on|off]|insert [sack]|sell [sack]]}, and for admins {@code /sacks reload} and
 * {@code /sacks admin <view|give|take|reset|log> <player> ...}, which work for offline players too.
 */
public final class SacksCommand implements TabExecutor {

    static final long MAX_ADMIN_AMOUNT = 1_000_000_000_000L;

    private final RoyalSacksPlugin plugin;

    public SacksCommand(RoyalSacksPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        MessageManager messages = plugin.messages();
        SackService service = plugin.service();
        SackMenu menu = plugin.menu();
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "" -> {
                if (!(sender instanceof Player player)) {
                    messages.send(sender, "players-only");
                    return true;
                }
                menu.openMain(player);
            }
            case "pickup" -> {
                if (!(sender instanceof Player player)) {
                    messages.send(sender, "players-only");
                    return true;
                }
                // /sacks pickup [on|off], or [sack|item] [on|off] for one sack or item
                String what = args.length > 1 && !isOnOff(args[1]) ? args[1] : null;
                String state = args.length > (what == null ? 1 : 2) ? args[what == null ? 1 : 2] : null;
                if (what == null) {
                    boolean on = state != null ? state.equalsIgnoreCase("on") : !service.pickupEnabled(player);
                    service.setPickup(player, on);
                    messages.send(player, on ? "pickup-on" : "pickup-off");
                    return true;
                }
                SackDefinition sack = service.registry().get(what.toLowerCase(Locale.ROOT));
                String item = SackRegistry.normalize(what);
                if (sack != null) {
                    boolean on = state != null ? state.equalsIgnoreCase("on") : !service.sackPickup(player, sack.id());
                    service.setSackPickup(player, sack.id(), on);
                    messages.send(player, on ? "pickup-sack-on" : "pickup-sack-off", Map.of("sack", sack.display()));
                } else if (service.registry().sackOf(item) != null) {
                    boolean on = state != null ? state.equalsIgnoreCase("on") : !service.itemPickup(player, item);
                    service.setItemPickup(player, item, on);
                    messages.send(player, on ? "pickup-item-on" : "pickup-item-off",
                            Map.of("item", service.matcher().displayName(item)));
                } else {
                    messages.sendPlain(sender, "usage", Map.of("label", label));
                }
                menu.refresh(player);
            }
            case "compact" -> {
                if (!(sender instanceof Player player)) {
                    messages.send(sender, "players-only");
                    return true;
                }
                String item = args.length > 1 ? SackRegistry.normalize(args[1]) : "";
                if (service.registry().compactOf(item) == null) {
                    messages.send(player, "compact-none");
                    return true;
                }
                boolean on = args.length > 2 ? args[2].equalsIgnoreCase("on") : !service.compactOn(player, item);
                service.setCompact(player, item, on);
                messages.send(player, on ? "compact-on" : "compact-off", Map.of("item", service.matcher().displayName(item)));
            }
            case "reload" -> {
                if (!sender.hasPermission("royalsacks.admin")) {
                    messages.send(sender, "no-permission");
                    return true;
                }
                plugin.reload();
                messages.send(sender, "reloaded");
            }
            case "insert", "sell" -> {
                if (!(sender instanceof Player player)) {
                    messages.send(sender, "players-only");
                    return true;
                }
                String sackId = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : null;
                if (sackId != null && service.registry().get(sackId) == null) {
                    messages.sendPlain(sender, "usage", Map.of("label", label));
                    return true;
                }
                if (sub.equals("insert")) {
                    service.insert(player, sackId, () -> menu.refresh(player));
                } else {
                    service.sell(player, sackId, menu.bazaar(), () -> menu.refresh(player));
                }
            }
            case "admin" -> admin(sender, args);
            default -> messages.sendPlain(sender, "usage", Map.of("label", label));
        }
        return true;
    }

    // /sacks admin <view|give|take|reset|log> <player> ...; works for offline players too
    private void admin(CommandSender sender, String[] args) {
        MessageManager messages = plugin.messages();
        if (!sender.hasPermission("royalsacks.admin")) {
            messages.send(sender, "no-permission");
            return;
        }
        if (args.length >= 2 && profileAdmin(sender, args)) {
            return;
        }
        if (args.length < 3) {
            messages.sendPlain(sender, "admin-usage", Map.of());
            return;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        OfflinePlayer target = Bukkit.getPlayerExact(args[2]);
        if (target == null) {
            target = Bukkit.getOfflinePlayerIfCached(args[2]);
        }
        if (target == null) {
            messages.sendPlain(sender, "player-not-found", Map.of("player", args[2]));
            return;
        }
        String name = target.getName() != null ? target.getName() : args[2];
        switch (action) {
            case "log" -> showLog(sender, target.getUniqueId(), name, args.length > 3 ? parsePage(args[3]) : 1);
            case "view" -> withKey(sender, target, name, args.length > 3 ? args[3] : null,
                    key -> view(sender, key, name));
            case "give", "take" -> {
                if (args.length < 5) {
                    messages.sendPlain(sender, "admin-usage", Map.of());
                    return;
                }
                String item = SackRegistry.normalize(args[3]);
                long amount;
                try {
                    amount = Long.parseLong(args[4]);
                } catch (NumberFormatException e) {
                    amount = 0;
                }
                // capped so a typo can't overflow the stored total and fail every later write for that player
                // take also accepts an id no sack lists any more, to clear what the menu can't show
                boolean listed = plugin.service().registry().sackOf(item) != null;
                if (amount <= 0 || amount > MAX_ADMIN_AMOUNT || (!listed && action.equals("give"))) {
                    messages.sendPlain(sender, "admin-usage", Map.of());
                    return;
                }
                long qty = amount;
                withKey(sender, target, name, args.length > 5 ? args[5] : null, key -> {
                    Map<String, String> values = Map.of("player", name, "item", item, "amount", String.format("%,d", qty));
                    if (action.equals("give")) {
                        messages.sendPlain(sender, plugin.service().give(key, item, qty, sender.getName())
                                ? "admin-gave" : "admin-failed", values);
                    } else {
                        plugin.service().take(key, item, qty, sender.getName(),
                                ok -> messages.sendPlain(sender, ok ? "admin-took" : "admin-failed", values));
                    }
                });
            }
            case "reset" -> {
                if (args.length < 4) {
                    messages.sendPlain(sender, "admin-usage", Map.of());
                    return;
                }
                boolean all = args[3].equalsIgnoreCase("all");
                List<String> items = all ? null : resetItems(args[3]);
                if (!all && items == null) {
                    messages.sendPlain(sender, "admin-usage", Map.of());
                    return;
                }
                String what = args[3].toLowerCase(Locale.ROOT);
                withKey(sender, target, name, args.length > 4 ? args[4] : null, key ->
                        plugin.service().reset(key, items, sender.getName(), removed -> messages.sendPlain(sender,
                                removed < 0 ? "admin-failed" : "admin-reset", Map.of("player", name, "sack", what,
                                        "amount", String.format("%,d", Math.max(0, removed))))));
            }
            default -> messages.sendPlain(sender, "admin-usage", Map.of());
        }
    }

    // old-data [move <player>], skyblock-removed [confirm], hand-back <player> <profile>; true when handled
    private boolean profileAdmin(CommandSender sender, String[] args) {
        MessageManager messages = plugin.messages();
        com.mystipixel.royalcommon.profile.ProfileScope profiles = plugin.profiles();
        String action = args[1].toLowerCase(Locale.ROOT);
        switch (action) {
            case "old-data" -> {
                if (args.length >= 4 && args[2].equalsIgnoreCase("move")) {
                    OfflinePlayer target = known(args[3]);
                    if (target == null) {
                        messages.sendPlain(sender, "player-not-found", Map.of("player", args[3]));
                        return true;
                    }
                    String name = target.getName() != null ? target.getName() : args[3];
                    profiles.moveOldData(target.getUniqueId()).whenComplete((outcome, error) ->
                            tellOutcome(sender, error == null ? outcome : null, name));
                    return true;
                }
                // the list arrives on the database thread
                profiles.oldData(50).whenComplete((players, error) -> Bukkit.getScheduler().runTask(plugin, () -> {
                    if (error != null) {
                        messages.send(sender, "failed");
                    } else if (players.isEmpty()) {
                        messages.sendPlain(sender, "old-data-none", Map.of());
                    } else {
                        List<String> names = new ArrayList<>();
                        for (UUID id : players) {
                            OfflinePlayer p = Bukkit.getOfflinePlayer(id);
                            names.add(p.getName() != null ? p.getName() : id.toString());
                        }
                        messages.sendPlain(sender, "old-data-list", Map.of("count", String.valueOf(players.size()),
                                "players", String.join(", ", names)));
                    }
                }));
                return true;
            }
            case "skyblock-removed" -> {
                if (args.length >= 3 && args[2].equalsIgnoreCase("confirm")) {
                    boolean done;
                    try {
                        done = profiles.confirmRemoval(sender.getName());
                    } catch (java.io.IOException e) {
                        plugin.getLogger().log(java.util.logging.Level.SEVERE, "Could not note the removal", e);
                        messages.send(sender, "failed");
                        return true;
                    }
                    messages.sendPlain(sender, done ? "skyblock-removed-confirmed" : "skyblock-removed-still-here", Map.of());
                } else {
                    messages.sendPlain(sender, "skyblock-removed-explain", Map.of());
                }
                return true;
            }
            case "hand-back" -> {
                if (args.length < 4) {
                    messages.sendPlain(sender, "admin-usage", Map.of());
                    return true;
                }
                OfflinePlayer target = known(args[2]);
                UUID profile;
                try {
                    profile = UUID.fromString(args[3]);
                } catch (IllegalArgumentException e) {
                    messages.sendPlain(sender, "admin-usage", Map.of());
                    return true;
                }
                if (target == null) {
                    messages.sendPlain(sender, "player-not-found", Map.of("player", args[2]));
                    return true;
                }
                String name = target.getName() != null ? target.getName() : args[2];
                profiles.handBack(target.getUniqueId(), profile).whenComplete((outcome, error) ->
                        tellHandBack(sender, error == null ? outcome : null, name));
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    private void tellOutcome(CommandSender sender, com.mystipixel.royalcommon.profile.ProfileScope.Outcome outcome,
                             String name) {
        String key = outcomeKey(outcome);
        plugin.messages().sendPlain(sender, key, Map.of("player", name));
    }

    // hand-back only works once the removal of RoyalSkyblock was confirmed on this server
    private void tellHandBack(CommandSender sender, com.mystipixel.royalcommon.profile.ProfileScope.Outcome outcome,
                              String name) {
        String key = outcome == com.mystipixel.royalcommon.profile.ProfileScope.Outcome.NOT_NOW
                ? "hand-back-not-now" : outcomeKey(outcome);
        plugin.messages().sendPlain(sender, key, Map.of("player", name));
    }

    private static OfflinePlayer known(String name) {
        OfflinePlayer target = Bukkit.getPlayerExact(name);
        return target != null ? target : Bukkit.getOfflinePlayerIfCached(name);
    }

    public static String outcomeKey(com.mystipixel.royalcommon.profile.ProfileScope.Outcome outcome) {
        return "profile-outcome-" + (outcome == null ? "failed" : outcome.name().toLowerCase(Locale.ROOT).replace('_', '-'));
    }

    // a sack id: its items; null when it isn't one
    private List<String> resetItems(String arg) {
        SackService service = plugin.service();
        SackDefinition sack = service.registry().get(arg.toLowerCase(Locale.ROOT));
        return sack == null ? null : sack.items();
    }

    // the player's sacks to act on: the given scope, their current one when online, the only one there is,
    // or one set per player; with several profiles and none given, they are listed to choose from
    private void withKey(CommandSender sender, OfflinePlayer target, String name, String scope, Consumer<SackKey> then) {
        MessageManager messages = plugin.messages();
        SackService service = plugin.service();
        UUID id = target.getUniqueId();
        if (scope != null) {
            if (scope.isBlank() || scope.length() > 64) {
                messages.sendPlain(sender, "admin-usage", Map.of());
                return;
            }
            // only a profile the player has: a typo must not store items where nobody can reach them
            if (target instanceof Player online && online.isOnline() && scope.equals(service.scopeOf(online))) {
                then.accept(new SackKey(id, scope));
                return;
            }
            service.knownScopes(id).whenComplete((known, error) -> {
                if (error != null) {
                    messages.send(sender, "failed");
                } else if (known.contains(scope)) {
                    then.accept(new SackKey(id, scope));
                } else {
                    messages.sendPlain(sender, "admin-unknown-scope", Map.of("player", name, "scope", scope,
                            "scopes", known.isEmpty() ? "-" : String.join(", ", known)));
                }
            });
            return;
        }
        if (target instanceof Player online && online.isOnline()) {
            SackKey key = service.keyFor(online);
            if (key == null) {
                messages.send(sender, service.whyNot(online));
                return;
            }
            then.accept(key);
            return;
        }
        if (!service.perProfile()) {
            then.accept(new SackKey(id, ScopeResolver.GLOBAL));
            return;
        }
        service.scopesOf(id).whenComplete((scopes, error) -> {
            if (error != null) {
                messages.send(sender, "failed");
            } else if (scopes.size() == 1) {
                then.accept(new SackKey(id, scopes.get(0)));
            } else if (scopes.isEmpty()) {
                messages.sendPlain(sender, "admin-no-sacks", Map.of("player", name));
            } else {
                messages.sendPlain(sender, "admin-choose-scope", Map.of("player", name, "scopes", String.join(", ", scopes)));
            }
        });
    }

    private void view(CommandSender sender, SackKey key, String name) {
        MessageManager messages = plugin.messages();
        SackService service = plugin.service();
        service.view(key).whenComplete((snapshot, error) -> {
            if (error != null) {
                messages.send(sender, "failed");
                return;
            }
            messages.sendPlain(sender, "admin-view-header", Map.of("player", name, "scope", key.scope()));
            for (SackDefinition sack : service.registry().all()) {
                Integer tier = snapshot.tiers().get(sack.id());
                int effective = sack.effectiveTier(tier == null ? 0 : tier);
                for (String item : sack.items()) {
                    long amount = snapshot.contents().getOrDefault(item, 0L);
                    if (amount > 0) {
                        messages.sendPlain(sender, "admin-view-line", Map.of("sack", sack.display(),
                                "item", item, "amount", String.format("%,d", amount)));
                    }
                }
                if (effective > 0) {
                    messages.sendPlain(sender, "admin-view-size", Map.of("sack", sack.display(),
                            "tier", sack.tiers().get(effective - 1).display()));
                }
            }
            // items stored before they were removed from a sack file: the menu can't show them
            snapshot.contents().forEach((item, amount) -> {
                if (amount > 0 && service.registry().sackOf(item) == null) {
                    messages.sendPlain(sender, "admin-view-line", Map.of("sack", messages.get("admin-view-unlisted"),
                            "item", item, "amount", String.format("%,d", amount)));
                }
            });
        });
    }

    static final int LOG_PAGE = 10;

    private void showLog(CommandSender sender, UUID owner, String name, int page) {
        MessageManager messages = plugin.messages();
        plugin.service().logOf(owner, (page - 1) * LOG_PAGE, LOG_PAGE).whenComplete((lines, error) -> {
            if (error != null) {
                messages.send(sender, "failed");
                return;
            }
            messages.sendPlain(sender, "admin-log-header", Map.of("player", name, "page", String.valueOf(page)));
            if (lines.isEmpty()) {
                messages.sendPlain(sender, "admin-log-empty", Map.of());
            }
            java.time.format.DateTimeFormatter format = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                    .withZone(java.time.ZoneId.systemDefault());
            for (SackStorage.LogLine line : lines) {
                messages.sendPlain(sender, "admin-log-line", Map.of(
                        "time", format.format(java.time.Instant.ofEpochMilli(line.at())),
                        "actor", line.actor(), "action", line.action(), "item", line.itemId(),
                        "amount", String.format("%,d", line.qty()), "scope", line.scope()));
            }
        });
    }

    private static int parsePage(String arg) {
        try {
            return Math.max(1, Integer.parseInt(arg));
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    private static boolean isOnOff(String arg) {
        return arg.equalsIgnoreCase("on") || arg.equalsIgnoreCase("off");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        List<String> options = new ArrayList<>();
        boolean admin = sender.hasPermission("royalsacks.admin");
        if (args.length == 1) {
            options.add("pickup");
            options.add("insert");
            options.add("sell");
            options.add("compact");
            if (admin) {
                options.add("reload");
                options.add("admin");
            }
        } else if (args.length == 2 && (args[0].equalsIgnoreCase("insert") || args[0].equalsIgnoreCase("sell"))) {
            plugin.service().registry().all().forEach(s -> options.add(s.id()));
        } else if (args.length == 2 && args[0].equalsIgnoreCase("pickup")) {
            options.addAll(List.of("on", "off"));
            plugin.service().registry().all().forEach(s -> options.add(s.id()));
            options.addAll(plugin.service().registry().items());
        } else if (args.length == 2 && args[0].equalsIgnoreCase("compact")) {
            plugin.service().registry().items().stream()
                    .filter(item -> plugin.service().registry().compactOf(item) != null).forEach(options::add);
        } else if (args.length == 3 && (args[0].equalsIgnoreCase("compact")
                || (args[0].equalsIgnoreCase("pickup") && !isOnOff(args[1])))) {
            options.addAll(List.of("on", "off"));
        } else if (admin && args.length == 2 && args[0].equalsIgnoreCase("admin")) {
            options.addAll(List.of("give", "take", "view", "reset", "log", "old-data", "skyblock-removed", "hand-back"));
        } else if (admin && args.length == 3 && args[0].equalsIgnoreCase("admin") && args[1].equalsIgnoreCase("old-data")) {
            options.add("move");
        } else if (admin && args.length == 3 && args[0].equalsIgnoreCase("admin")
                && args[1].equalsIgnoreCase("skyblock-removed")) {
            options.add("confirm");
        } else if (admin && args.length == 3 && args[0].equalsIgnoreCase("admin")) {
            Bukkit.getOnlinePlayers().forEach(p -> options.add(p.getName()));
        } else if (admin && args.length == 4 && args[0].equalsIgnoreCase("admin")
                && args[1].equalsIgnoreCase("reset")) {
            options.add("all");
            plugin.service().registry().all().forEach(sack -> options.add(sack.id()));
        } else if (admin && args.length == 4 && args[0].equalsIgnoreCase("admin")
                && (args[1].equalsIgnoreCase("give") || args[1].equalsIgnoreCase("take"))) {
            options.addAll(plugin.service().registry().items());
        }
        String typed = args[args.length - 1].toLowerCase(Locale.ROOT);
        options.removeIf(o -> !o.toLowerCase(Locale.ROOT).startsWith(typed));
        return options;
    }
}

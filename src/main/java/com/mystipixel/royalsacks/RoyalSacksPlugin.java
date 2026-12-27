package com.mystipixel.royalsacks;

import com.mystipixel.royalcommon.storage.DatabaseSettings;
import com.mystipixel.royalcommon.hooks.RoyalItemsCheck;
import com.mystipixel.royalcommon.config.MissingKeys;
import com.mystipixel.royalcommon.config.ConfigFile;
import com.mystipixel.royalcommon.config.BadYamlException;
import com.mystipixel.royalcommon.storage.DbExecutor;
import com.mystipixel.royalcommon.profile.ProfileKey;
import com.mystipixel.royalcommon.profile.ProfileListener;
import com.mystipixel.royalcommon.profile.ProfileRows;
import com.mystipixel.royalcommon.profile.ProfileScope;
import com.mystipixel.royalcommon.profile.Skyblock;
import com.mystipixel.royalcommon.storage.MainQueue;
import com.mystipixel.royalcommon.storage.ServerId;
import com.mystipixel.royalsacks.api.SacksApi;
import com.mystipixel.royalsacks.command.SacksCommand;
import com.mystipixel.royalsacks.gui.SackHolder;
import com.mystipixel.royalsacks.gui.SackMenu;
import com.mystipixel.royalsacks.gui.SackMenuListener;
import com.mystipixel.royalsacks.hooks.BazaarHook;
import com.mystipixel.royalsacks.hooks.EconGuardHook;
import com.mystipixel.royalsacks.hooks.SacksExpansion;
import com.mystipixel.royalsacks.hooks.SkyblockSave;
import com.mystipixel.royalsacks.hooks.TelekinesisListener;
import com.mystipixel.royalsacks.hooks.VaultHook;
import com.mystipixel.royalsacks.item.ItemMatcher;
import com.mystipixel.royalsacks.message.MessageManager;
import com.mystipixel.royalsacks.sack.GivenItemsListener;
import com.mystipixel.royalsacks.sack.PickupListener;
import com.mystipixel.royalsacks.sack.SackDefinition;
import com.mystipixel.royalsacks.sack.SackRegistry;
import com.mystipixel.royalsacks.sack.SackService;
import com.mystipixel.royalsacks.sack.TierOrderCheck;
import com.mystipixel.royalsacks.sack.SackKey;
import com.mystipixel.royalsacks.scope.SackScopes;
import com.mystipixel.royalsacks.scope.ScopeResolver;
import com.mystipixel.royalsacks.storage.SackRows;
import com.mystipixel.royalsacks.storage.SackStorage;
import com.mystipixel.royalsacks.util.BundledYaml;
import com.mystipixel.royalsacks.util.UpgradeNotes;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;

/**
 * RoyalSacks: per-profile material storage that items go into when picked up. Scoped per RoyalSkyblock
 * profile when PlaceholderAPI resolves one (see {@link ScopeResolver}), otherwise one set of sacks per player.
 */
public final class RoyalSacksPlugin extends JavaPlugin {

    private static final List<String> BUNDLED_SACKS = List.of("agronomy", "mining", "combat", "foraging", "fishing");

    private SackStorage storage;
    private DbExecutor db;
    private ScopeResolver scopes;
    private ProfileScope profiles;
    private MessageManager messages;
    private SackService service;
    private SackMenu menu;
    private BukkitTask flushTask;
    private Set<String> itemIds = Set.of();
    private final RoyalItemsCheck royalItems = new RoyalItemsCheck();
    // typed as Object so this class loads without PlaceholderAPI
    private Object expansion;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        addNewSettings();
        if (!new File(getDataFolder(), "menus.yml").exists()) {
            saveResource("menus.yml", false);
        }
        File sackFolder = new File(getDataFolder(), "sacks");
        if (!sackFolder.exists()) {
            for (String sack : BUNDLED_SACKS) {
                saveResource("sacks/" + sack + ".yml", false);
            }
        }
        try {
            this.storage = openStorage();
        } catch (Exception e) {
            getLogger().log(Level.SEVERE, "Storage failed to initialise, disabling RoyalSacks.", e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        // a queue, not plain scheduler tasks: an eco plugin's reload cancels those, and a move would stay closed
        this.db = new DbExecutor("RoyalSacks", MainQueue.bukkit(this), getLogger());
        this.messages = new MessageManager(this);
        VaultHook vault = new VaultHook();
        if (!vault.setup()) {
            getLogger().info("No Vault economy found; sack tiers that cost coins can't be bought.");
        }
        EconGuardHook econGuard = new EconGuardHook(getLogger());
        if (econGuard.isPresent()) {
            getLogger().info("EconGuard detected: coins paid for bigger sacks are reported to it.");
        }
        try {
            this.profiles = ProfileScope.builder(this)
                    .perPlayerWord(ScopeResolver.GLOBAL)
                    .rows(new SackRows(storage, ScopeResolver.GLOBAL), storage.tx(), db, "royalsacks",
                            ServerId.resolve(getConfig().getString("storage.server-id", ""), getDataFolder().toPath()))
                    .listener(new Profiles())
                    .build();
        } catch (IOException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "Could not set up profiles, disabling RoyalSacks: " + e.getMessage(), e);
            db.shutdown(Duration.ofSeconds(5));
            storage.close();
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        this.service = new SackService(db, storage, messages, vault, econGuard, new SkyblockSave(), getLogger(),
                new SackScopes(profiles, () -> scopes));
        this.menu = new SackMenu(service, messages, BundledYaml.load(this, "menus.yml"), new BazaarHook());
        // eco plugins register their items a few ticks after the server finishes starting, so EcoItems ids
        // don't resolve yet: load quietly now, then retry until they appear
        boolean eco = getServer().getPluginManager().isPluginEnabled("eco");
        reload(!eco);
        if (eco && service.matcher().unknownCount() > 0) {
            getServer().getScheduler().runTaskLater(this, () -> resolveItems(1, service.matcher().unknownCount()), 1L);
        }

        getServer().getPluginManager().registerEvents(new PickupListener(service), this);
        // off unless the server's config.yml turns it on
        if (setting("pickup.catch-given-items", false)) {
            GivenItemsListener given = new GivenItemsListener(this, service);
            service.onHanding(given::touch);
            getServer().getPluginManager().registerEvents(given, this);
        }
        if (eco) {
            // eco's telekinetic drops go straight into the inventory, past the pickup listener
            getServer().getPluginManager().registerEvents(new TelekinesisListener(service), this);
        }
        getServer().getPluginManager().registerEvents(new SackMenuListener(this, service, menu), this);
        try {
            profiles.start();
        } catch (Exception e) {
            getLogger().log(Level.SEVERE, "Could not start profiles, disabling RoyalSacks: " + e.getMessage(), e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        SacksCommand command = new SacksCommand(this);
        getCommand("sacks").setExecutor(command);
        getCommand("sacks").setTabCompleter(command);
        if (getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            SacksExpansion placeholders = new SacksExpansion(this, service, getPluginMeta().getVersion());
            placeholders.register();
            getServer().getPluginManager().registerEvents(placeholders, this);
            this.expansion = placeholders;
        }
        SacksApi.bind(service);
        service.pruneLog(getConfig().getInt("log.keep-days", 30));

        // a reload with players online
        for (Player player : getServer().getOnlinePlayers()) {
            service.join(player);
        }
        getLogger().info("RoyalSacks enabled with " + service.registry().all().size() + " sacks holding "
                + service.registry().items().size() + " items.");
        upgradeNotes();
    }

    // a value from the server's own config.yml, or fallback when it doesn't say (the jar's defaults don't count)
    // pay-from-sacks ships switched on, but a server that has not chosen keeps the old behaviour
    private void addNewSettings() {
        ConfigFile file = ConfigFile.of(this, "config.yml").build();
        try {
            file.load();
        } catch (BadYamlException broken) {
            return;     // getConfig() has logged what is wrong with it
        }
        if (MissingKeys.in(file).leaveOut("upgrades.pay-from-sacks").applyAndLog()) {
            reloadConfig();
        }
    }

    private boolean setting(String path, boolean fallback) {
        return getConfig().isSet(path) ? getConfig().getBoolean(path) : fallback;
    }

    private void upgradeNotes() {
        List<YamlConfiguration> bundled = new ArrayList<>();
        for (String sack : BUNDLED_SACKS) {
            YamlConfiguration yaml = bundled("sacks/" + sack + ".yml");
            if (yaml != null) {
                bundled.add(yaml);
            }
        }
        YamlConfiguration menus = bundled("menus.yml");
        List<String> buttons = menus == null ? List.of() : UpgradeNotes.missingButtons(menus,
                YamlConfiguration.loadConfiguration(new File(getDataFolder(), "menus.yml")));
        UpgradeNotes.log(UpgradeNotes.missingItems(bundled, service.registry().items()), buttons, getLogger()::info);
    }

    private YamlConfiguration bundled(String path) {
        try (InputStream in = getResource(path)) {
            return in == null ? null
                    : YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return null;
        }
    }

    @Override
    public void onDisable() {
        SacksApi.bind(null);
        if (profiles != null) {
            profiles.stop();
        }
        if (flushTask != null) {
            flushTask.cancel();
        }
        for (Player player : getServer().getOnlinePlayers()) {
            if (player.getOpenInventory().getTopInventory().getHolder(false) instanceof SackHolder) {
                player.closeInventory();
            }
        }
        if (expansion != null) {
            ((SacksExpansion) expansion).unregister();
        }
        if (service != null) {
            service.shutdown(Duration.ofSeconds(10));
        } else if (db != null) {
            db.shutdown(Duration.ofSeconds(10));
        }
        if (storage != null) {
            storage.close();
        }
    }

    /** Re-reads config.yml, messages.yml, menus.yml and sacks/. Storage settings need a restart. */
    public void reload() {
        reload(true);
    }

    private static final int ITEM_RETRIES = 30;

    // once a retry resolves more ids than the last, eco has loaded its items; whatever is still unknown is
    // reported then (or after ITEM_RETRIES seconds if nothing ever resolves)
    private void resolveItems(int attempt, int unknownBefore) {
        if (!isEnabled()) {
            return;
        }
        ItemMatcher quiet = new ItemMatcher(itemIds, warning -> { }, royalItems);
        boolean settled = quiet.unknownCount() == 0 || quiet.unknownCount() < unknownBefore || attempt >= ITEM_RETRIES;
        if (!settled) {
            getServer().getScheduler().runTaskLater(this, () -> resolveItems(attempt + 1, unknownBefore), 20L);
            return;
        }
        ItemMatcher matcher = quiet.unknownCount() == 0 ? quiet : new ItemMatcher(itemIds, getLogger()::warning, royalItems);
        service.configure(service.registry(), matcher, service.settings());
    }

    private void reload(boolean warnUnknownItems) {
        reloadConfig();
        messages.reload();
        this.scopes = new ScopeResolver(getConfig().getString("sacks.scope-placeholder", "%royalskyblock_profile_id%"),
                scopes, getLogger()::warning);
        SackRegistry registry = SackRegistry.load(new File(getDataFolder(), "sacks"), getLogger()::warning);
        TierOrderCheck.check(registry, new File(getDataFolder(), "data/size-order.yml"), getLogger()::warning);
        Set<String> ids = new LinkedHashSet<>(registry.items());
        for (SackDefinition sack : registry.all()) {
            ids.add(SackRegistry.normalize(sack.icon()));
            sack.tiers().forEach(t -> t.items().forEach(cost -> ids.add(cost.itemId())));
        }
        this.itemIds = ids;
        ItemMatcher matcher = new ItemMatcher(ids, warnUnknownItems ? getLogger()::warning : warning -> { }, royalItems);
        ConfigurationSection pickup = getConfig().getConfigurationSection("pickup");
        SackService.Settings settings = new SackService.Settings(
                pickup == null || pickup.getBoolean("enabled-by-default", true),
                pickup == null || pickup.getBoolean("action-bar", true),
                Math.max(1, pickup == null ? 60 : pickup.getLong("full-warning-seconds", 60)) * 1000L,
                // new options keep the old behaviour on servers whose config.yml predates them
                setting("upgrades.pay-from-sacks", false));
        if (flushTask != null) {
            flushTask.cancel();
            service.flush();
        }
        service.configure(registry, matcher, settings);
        menu.reload(BundledYaml.load(this, "menus.yml"));
        long flushTicks = Math.max(1, pickup == null ? 3 : pickup.getLong("flush-seconds", 3)) * 20L;
        this.flushTask = getServer().getScheduler().runTaskTimer(this, service::flush, flushTicks, flushTicks);
    }

    /** The shared profile helper, for staff commands. */
    public ProfileScope profiles() {
        return profiles;
    }

    private static SackKey sackKey(ProfileKey key) {
        return new SackKey(key.player(), key.scope() == null ? ScopeResolver.GLOBAL : key.scope());
    }

    // what the profile helper tells RoyalSacks; the moves themselves are SackRows
    private final class Profiles implements ProfileListener {

        @Override
        public void loaded(ProfileKey key, boolean join) {
            if (service != null) {
                service.profileLoaded(sackKey(key));
            }
        }

        @Override
        public void forget(ProfileKey key) {
            SackKey sacks = sackKey(key);
            Player player = getServer().getPlayer(key.player());
            if (player != null && player.getOpenInventory().getTopInventory().getHolder(false) instanceof SackHolder holder
                    && sacks.equals(holder.key())) {
                player.closeInventory();
            }
            if (service != null) {
                service.forget(sacks);
            }
        }

        @Override
        public void beforeSwitch(Skyblock.BeforeSwitch event) {
            // a withdrawal or upgrade still waiting on the database belongs to the profile being left
            if (service != null && !event.forced() && service.busy(event.player())) {
                event.deny(messages.get("busy"));
            }
        }

        @Override
        public void oldDataWaits(java.util.UUID player) {
            Player online = getServer().getPlayer(player);
            if (online != null) {
                messages.send(online, "old-sacks-wait");
            }
        }

        @Override
        public void oldDataMoved(ProfileKey to) {
            Player online = getServer().getPlayer(to.player());
            if (online != null) {
                messages.send(online, "old-sacks-moved");
            }
        }

        @Override
        public void moved(ProfileKey from, ProfileKey to, ProfileRows.Why why) {
            getLogger().info(to == null ? "Deleted the sacks of " + from + " (" + why + ")."
                    : "Moved the sacks of " + from + " to " + to + " (" + why + ").");
        }
    }

    private SackStorage openStorage() throws Exception {
        ConfigurationSection s = getConfig().getConfigurationSection("storage");
        if (s == null) {
            s = getConfig().createSection("storage");
        }
        File sqliteFile = new File(getDataFolder(), s.getString("sqlite-file", "sacks.db"));
        if (SackStorage.usesMysql(s.getString("type", "SQLITE"), sqliteFile, getLogger())) {
            ConfigurationSection my = s.getConfigurationSection("mysql");
            if (my == null) {
                my = s.createSection("mysql");
            }
            SackStorage opened = SackStorage.mysql(new SackStorage.MySqlSettings(my.getString("host", "localhost"),
                    my.getInt("port", 3306), my.getString("database", "royalsacks"), my.getString("username", "root"),
                    my.getString("password", ""), my.getString("properties", DatabaseSettings.DEFAULT_MYSQL_PROPERTIES), my.getInt("pool-size", 10)));
            getLogger().info("Connected to MySQL storage.");
            return opened;
        }
        File folder = getDataFolder();
        if (!folder.exists() && !folder.mkdirs()) {
            throw new IllegalStateException("Could not create " + folder.getAbsolutePath());
        }
        return SackStorage.sqlite(sqliteFile);
    }

    public MessageManager messages() {
        return messages;
    }

    public SackService service() {
        return service;
    }

    public SackMenu menu() {
        return menu;
    }
}

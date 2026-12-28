## 2026.53.0 - 2026-12-28

A small update for servers with RoyalSkyblock. Without RoyalSkyblock nothing changes.

### Before you update
- Back up `plugins/RoyalSacks/` and your database, as before any update. No settings or database tables change, so you can go back to 2026.52.5. Coming from an older version? Read the notes of the versions in between first.
- **If you use RoyalSkyblock, update both together.** RoyalSkyblock 2026.52.2 and newer still work, but 2026.53.0 is best.
- If several servers share one database, stop them all and update them together.

### Fixes
- Sacks from before RoyalSkyblock are moved to a player's profile more safely.

## 2026.52.5 - 2026-12-27

### Before you update
- **If you use RoyalItems, update it to 2026.52.4 at the same time.** An older one that writes its name and lore on items makes them something sacks don't take. No settings or database tables change.

### Changes
- Sacks take the plain vanilla item, and items come out plain. RoyalItems 2026.52.4 only shows its lines and doesn't write on items any more, so nothing looks different to players.
- Items that an older RoyalItems wrote on don't go into sacks any more. The [RoyalItems upgrade notes](https://github.com/RoyalMCPlugins/RoyalItems/blob/main/UPGRADING.md) say how to clean them before you update.

## 2026.52.4 - 2026-12-27

### Before you update
- Back up `plugins/RoyalSacks/` and your database, as before any update. This version changes no database tables.
- **If `storage.type` is `MARIADB`:** older versions didn't know that word and kept sacks in the local file (`sacks.db`). **From this version the server uses the database**, so sacks from the file won't be there. To go on with the file, set `storage.type: SQLITE` before you start the new version. If you use the database and later go back to an older version, write `MYSQL` there first, or it uses the file again. The console tells you when a local file is still there. `MYSQL` and `SQLITE` work as before.

### Features
- `MARIADB` works as a storage type and means the same as `MYSQL`.

### Fixes
- An unknown `storage.type` is named in the console. The server then uses SQLite until it is fixed, as before.

## 2026.52.3 - 2026-12-26

This version makes sacks work better with RoyalSkyblock profiles and coops. Without RoyalSkyblock, sacks work as before.

### Before you update
- **Back up `plugins/RoyalSacks/` and your database first.** The first start only adds new tables. Without RoyalSkyblock you can still go back to 2026.52.2. With RoyalSkyblock, restore your backup to go back.
- Stop and update all servers that share one database together. On MySQL, the database user needs the rights `CREATE` and `DROP`.
- **With RoyalSkyblock you need RoyalSkyblock 2026.52.2 or newer**, best 2026.52.4. With an older one sacks stay closed, and the console says why.
- One new setting, `storage.server-id`, is added to your `config.yml`, after a backup. Leave it empty: each server then makes its own id in `server-id.txt`. If you copy the plugin folder to another server later, leave `server-id.txt` out.
- `messages.yml` is not changed, so the help of `/sacks admin` does not list the new commands on existing servers. They work anyway.

**If you already use RoyalSkyblock:** sacks that are on profiles stay there. If some players still have old sacks without a profile, those are not moved by themselves. `/sacks admin old-data` lists these players, and `/sacks admin old-data move <player>` moves one.

**If you add RoyalSkyblock later:** each player's sacks, with their sizes, move once to the oldest profile they own that isn't Ironman. This happens by itself when they join.

- Old sacks never go onto an Ironman profile. Players who only have Ironman profiles get a message, and their sacks wait until they have another profile.
- A copy is made before the first move: `sacks.db.before-profiles`, or tables ending in `_before_profiles` on MySQL.
- On MySQL the move starts five minutes after the first start. Until then, players with old sacks can't open them. If some of your servers on that database don't have RoyalSkyblock, start those first.
- If such a server used the database in the last 30 days, nothing moves by itself. The console says so, and staff use the `old-data` commands above. The same goes if the server ran without RoyalSkyblock while the `RoyalSkyblock` folder was still in `plugins`.

**If you removed RoyalSkyblock, or remove it one day:** when RoyalSkyblock is missing on a server that used it, sacks stay closed. If you removed it earlier and its folder is still in `plugins`, this can also happen right after this update.

- If it is gone for good, run `/sacks admin skyblock-removed confirm` and restart. This counts for all Royal plugins on that server. Then every player has one set of sacks again.
- **Only confirm when no server on that database runs RoyalSkyblock any more.**
- Sacks on profiles stay stored. `/sacks admin hand-back <player> <profile>` gives the sacks of one profile, by its id, to the player. `/sacks admin view <player> list` shows the ids.

### Features
- New staff commands: `/sacks admin old-data`, `skyblock-removed` and `hand-back`. They need `royalsacks.admin`.
- Players get a clear message when their sacks are still loading, are closed, or were moved to a profile.
- With EconGuard 2026.52.2, coins paid for bigger sacks are reported with the profile. EconGuard stays optional.

### Fixes
- Sacks are moved more safely when a player leaves a coop, also after a crash.
- Coins stay correct when a sack upgrade fails.

### Not tested
- RoyalSkyblock profiles on MariaDB. They were tested on SQLite and MySQL 8.4.
- The automatic move of old sacks on a live server with MySQL. It was tested with SQLite. On MySQL we tested the `old-data` commands.

## 2026.52.2 - 2026-12-25

A small safety release. We recommend updating soon if you use RoyalSkyblock.

### Before you update
- Back up `plugins/RoyalSacks/` and your database, as before any update. This version adds no settings and changes no database tables, so you can go back to 2026.52.1.
- **Only if you use RoyalSkyblock and changed or blanked `sacks.scope-placeholder`, or don't have PlaceholderAPI:** sacks now follow the profile. What players stored in shared sacks before stays saved, but is not moved to a profile. Ask players to empty their sacks before you update. Afterwards, `/sacks admin view <player> <scope>` shows what is left, where the scope is the value your old placeholder gave.

### Changes
- With RoyalSkyblock, each profile always has its own sacks, whatever `sacks.scope-placeholder` says. If the setting holds something else, the console says once that it is not used.
- PlaceholderAPI is no longer needed for sacks per profile.
- Without RoyalSkyblock nothing changes: one set of sacks per player, or per profile of another profile plugin through its placeholder.

## 2026.52.1 - 2026-12-25

### Before you update
- Back up `plugins/RoyalSacks/` and your database. The update only adds new tables, so you can go back to 2026.52.0 if you need to.
- New settings are added to your `config.yml` with their comments, after a backup.
- Paying for sack upgrades from sacks is on for new installs, but stays off on existing servers. To turn it on, add `pay-from-sacks: true` under `upgrades:` by hand.
- `menus.yml` and your sack files are not changed. The log lists what is missing. To get the new pickup button in the sack menu, add the `pickup-on` and `pickup-off` buttons under `sack:` in `menus.yml` by hand.

### Features
- Players can turn auto-pickup on or off for one sack or one item. Use the button in the menu, the drop key on an item, or `/sacks pickup <sack|item> [on|off]`.
- The main menu has pages when there are more than 14 sacks.
- Upgrade costs can be paid with items from sacks (`upgrades.pay-from-sacks`). See above for existing servers.
- Sacks can turn items into their compact form, for example ingots into blocks. Add a `compact:` rule with `into` and `amount` to a sack file. No sack has one by default. Players switch it with `/sacks compact <item> [on|off]`.
- `pickup.catch-given-items` also puts items into sacks that other plugins give straight into the inventory. Off by default. A change needs a restart.
- Admin commands work for offline players: `/sacks admin view`, `give`, `take` and `reset`. You can add a profile at the end.
- `/sacks admin log <player> [page]` shows withdrawals, upgrades, sales and admin changes of a player's sacks. Entries are kept for 30 days (`log.keep-days`).
- RoyalBazaar 2026.52.3 can sell from sacks with Sell All. Turn it on in RoyalBazaar with `trading.sell-all.include-sacks`.

### Fixes
- Items and coins stay correct after a crash or a server stop.
- Placeholders work in TAB and scoreboard plugins that ask for them in the background.
- Normal items that got their RoyalItems look under older RoyalItems settings now go into sacks.
- One server that hangs no longer holds up the other servers on the same MySQL database for long.

### Not tested
- MariaDB.

## 2026.52.0 - 2026-12-24

### Before you update
- Back up `plugins/RoyalSacks/` first.
- **Existing `sacks/` files and `menus.yml` are not changed.** The new default items and the Insert and Sell buttons have to be added by hand: copy them from the files in the jar, or delete a file to get the new default. The log lists what is missing at startup.
- Selling to the Bazaar needs RoyalBazaar 2026.52.2.
- Custom items that don't stack, such as tools and armor, no longer go into sacks. The ones already stored can still be taken out.

### Features
- Put your whole inventory into your sacks with a button or `/sacks insert`.
- Sell sack contents on RoyalBazaar with a button or `/sacks sell`.
- Telekinesis drops go into sacks.
- Sacks follow RoyalSkyblock profiles and coop rules when a member leaves or a profile is deleted (RoyalSkyblock 2026.52.1).
- Sack upgrades are reported to EconGuard when it is installed.
- A fuller API for other plugins.

### Fixes
- Picking up with a full inventory no longer loses part of a stack.
- Upgrades, withdrawals and payouts are handled more safely.
- Items with data of their own, such as potions and filled bundles, stay out of sacks, so nothing on them is lost.
- Items that no sack lists any more can still be taken out.
- Hex colours work in names.

## 2026.50.0 - 2026-12-10

### Fixes
- log which Vault economy is in use (`5e4c64d`)
- follow Vault's current economy provider (#7) (`da07b22`)

## 2026.42.2 - 2026-10-15

### Fixes
- store RoyalItems-dressed vanilla drops and add a pickup API for collected items (`06c10bb`)

## 2026.42.1 - 2026-10-15

### Features
- lock sacks behind an optional permission (`1f3d28f`)
- enchanted EcoItems forms in the bundled sacks (`b2d23c0`)

### Fixes
- show EcoItems item names in sack messages and menus (`b37c0c7`)
- retry EcoItems ids until eco has registered its items (`1339d93`)
- resolve EcoItems ids once eco has loaded its items (`9c9c2b7`)

## 2026.42.0 - 2026-10-15

### Features
- per-profile sacks with auto-pickup, withdraw and sizes (`fc0631e`)

### Fixes
- shutdown, profile-switch and permission edge cases from review (`3a06537`)
- restore the shade relocations block (`8042d35`)

### Other
- Initial commit (`96f4a3d`)


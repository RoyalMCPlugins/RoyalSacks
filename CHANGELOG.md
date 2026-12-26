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


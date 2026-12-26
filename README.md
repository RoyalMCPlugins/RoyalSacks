# RoyalSacks

Hypixel-style sacks for Paper. Items a player picks up go straight into a sack instead of filling their
inventory, and `/sacks` shows what is stored, takes it back out, and buys bigger sacks.

Part of the Royal plugin suite. Works standalone; sacks are per profile when RoyalSkyblock is installed.
Requires Paper 26.2 or newer (Java 25).

---

## How it works

- **Sacks** are files in `plugins/RoyalSacks/sacks/`. Each lists the items it holds and its sizes. Five ship
  by default: Agronomy, Mining, Combat, Foraging and Fishing.
- **Pickup.** When a player picks up an item that one of their sacks holds and the sack has room, it goes into
  the sack, also when the inventory is full. Whatever doesn't fit stays in the inventory or on the ground as
  normal. Items dropped for another player only (`Item#setOwner`) are left for that player. Players turn this off with
  `/sacks pickup off` (remembered across servers sharing a database), or only for one sack or item: the hopper
  button in a sack, the drop key (Q) on an item there, or `/sacks pickup <sack|item> [on|off]`.
  Drops that eco pushes straight into the inventory (Telekinesis) go to the sack too.
  Items other plugins put straight into the inventory without a drop event (some eco rewards) can go in as
  well with `pickup.catch-given-items: true`; off unless you turn it on. Items the player moves themselves,
  and anything given while another inventory is open, stay where they are.
- **Taking items out.** In a sack, left-click an item for one stack, right-click to fill the inventory.
- **Putting items in.** "Put inventory into sacks" in the menu, or `/sacks insert [sack]`, moves every stack a
  sack holds from the inventory into it.
- **Selling.** With RoyalBazaar 2026.52.2 or later, "Sell sacks now" in the menu, "Sell this
  sack" in a sack, or `/sacks sell [sack]` sells the contents to the Bazaar's buy orders. The Bazaar runs its
  usual checks (permission, Ironman, frozen items...); what it can't sell stays in the sack.
- **Sizes.** Every item in a sack holds up to the sack's size (Small holds 2,240 of each). Bigger sizes are
  bought in the sack's menu with coins (Vault) and items. With `upgrades.pay-from-sacks: true` (in the shipped
  config) item costs the inventory lacks come out of the sacks, in the same database transaction as the
  upgrade; a config.yml without the option keeps paying from the inventory only. A first size with no cost is
  free for everyone; the shipped Small size is.
- **Compacting.** A sack file can turn full sets of an item into another item a sack holds as items come in,
  for example 160 cobblestone into one enchanted cobblestone (see the commented `compact:` block in
  `mining.yml`). Nothing compacts unless a rule is set. Players can turn a rule off for themselves with
  `/sacks compact <item> off`.
- **More than 14 sacks.** The overview gets page arrows when there are more sacks than `sack-slots`.
- **EconGuard.** Optional. With [EconGuard](https://github.com/RoyalMCPlugins/EconGuard) installed, coins paid for
  bigger sacks are reported to it as `sacks/upgrade`, and given back ones as `sacks/upgrade-refund`. Sack sales
  are in its ledger too, as `bazaar/sell`, because RoyalBazaar reports every sale it makes.
- **Per profile.** With RoyalSkyblock, each profile has its own sacks; RoyalSacks asks RoyalSkyblock for the
  active profile, so PlaceholderAPI isn't needed and `sacks.scope-placeholder` is not used. Without RoyalSkyblock
  each player has one set. A player whose profile is still loading has no sacks for that moment, so nothing
  moves into or out of an Ironman profile. Needs a RoyalSkyblock new enough for the shared profile support of
  the Royal plugins; with an older one, or with RoyalSkyblock installed but not running, sacks stay closed and
  the console says why.
  - **Adding RoyalSkyblock:** each player's sacks from before (contents and sizes) go to their oldest own
    profile that is not Ironman, once, after a copy of the tables. This happens by itself only when nothing can
    have been mixed up before; otherwise staff move them with `/sacks admin old-data`. On MySQL, start servers
    without RoyalSkyblock first if they share the database.
  - **Coops:** a member paid out on leaving gets their sacks for that coop, sizes included, on the profile they
    land on; with forfeit rules, a member who claims gets the contents (not the sizes), and what nobody claims in
    time is deleted; a deleted profile's sacks are deleted (former members keep theirs until their payout). Each
    move is noted on disk first and done exactly once, also across a crash.
  - A switch the player asks for waits while a withdrawal or upgrade is still saving. Coins a failed upgrade owes
    to a profile the player had left are paid when they are back on it.
  - **Removing RoyalSkyblock for good:** sacks stay closed until staff confirm it with
    `/sacks admin skyblock-removed confirm`; from the next start each player has one set again. Islands and
    other profiles' things can't be reached without RoyalSkyblock; nothing is deleted, so putting it back brings
    it all back. `/sacks admin hand-back <player> <profile>` gives one profile's sacks to its player.
  - Files: `royalskyblock-seen.yml` and `profile-moves.yml` in the plugin folder, three `royalsacks_profile_...`
    tables, and `storage.server-id` for servers that share one database.

- **Enchanted items.** Each bundled sack also holds the EcoItems enchanted forms of its items
  (`ecoitems:enchanted_cobblestone`, `ecoitems:enchanted_coal_block` in the Mining Sack), the same ids the
  RoyalMinions compactors make. Ids that don't exist on the server are skipped with one startup warning.
  Existing installs keep their `sacks/` files: copy the new lines in, or delete the folder to get the defaults.

- **Locked sacks.** A sack file can set `permission: royalsacks.sack.mining`. Players without it can't
  open, fill or empty that sack (the menu shows it as locked), so quests, collections or ranks can unlock
  it by granting the permission. What a player already stored stays in the database.

Items are matched like RoyalBazaar matches them: `wheat` is a plain vanilla wheat stack (no name, lore,
enchantments or plugin data), and anything with a namespace (`ecoitems:enchanted_wheat`) is an eco item. With
RoyalItems installed, its dressed vanilla drops count as the plain item, and withdrawals come out dressed.

## Commands

| Command | Permission | |
|---|---|---|
| `/sacks` | `royalsacks.use` | Open your sacks |
| `/sacks pickup [sack\|item] [on\|off]` | `royalsacks.use` | Toggle auto-pickup, for everything or one sack or item |
| `/sacks compact <item> [on\|off]` | `royalsacks.use` | Turn a compact rule on or off for yourself |
| `/sacks insert [sack]` | `royalsacks.use` | Move inventory items into sacks |
| `/sacks sell [sack]` | `royalsacks.use` | Sell sack contents on RoyalBazaar |
| `/sacks reload` | `royalsacks.admin` | Reload config, messages, menus and sacks |
| `/sacks admin view <player> [profile]` | `royalsacks.admin` | List what a player's sacks hold and their sizes |
| `/sacks admin give <player> <item> <amount> [profile]` | `royalsacks.admin` | Add to a player's sacks (ignores size) |
| `/sacks admin take <player> <item> <amount> [profile]` | `royalsacks.admin` | Remove from a player's sacks |
| `/sacks admin reset <player> <sack\|all> [profile]` | `royalsacks.admin` | Empty a sack (sizes stay) |
| `/sacks admin log <player> [page]` | `royalsacks.admin` | Withdrawals, upgrades, sales and admin changes, newest first |
| `/sacks admin old-data [move <player>]` | `royalsacks.admin` | List players with sacks from before RoyalSkyblock, or move one player's |
| `/sacks admin skyblock-removed [confirm]` | `royalsacks.admin` | Explain, or confirm, that RoyalSkyblock was removed for good |
| `/sacks admin hand-back <player> <profile>` | `royalsacks.admin` | After a removal: give one profile's sacks to its player |

Admin commands work for offline players too. Online, they act on the current profile's sacks; offline with
per-profile sacks, give the profile id (the command lists the ones the player has). The log keeps
`log.keep-days` days (30 by default).

## Files

| File | Holds |
|---|---|
| `config.yml` | storage, per-profile placeholder, pickup, upgrade and log settings |
| `sacks/*.yml` | one sack per file: display name, icon, items, sizes and their costs |
| `menus.yml` | menu layout and text |
| `messages.yml` | chat text |

An item may be in one sack only; a second sack listing it logs a warning and skips it.

The plugin never rewrites `sacks/` or `menus.yml` once they exist, so after an update new default items and
menu buttons (such as Insert and Sell) don't appear on their own. At startup it logs which default items are in
none of your sacks and which buttons your `menus.yml` lacks; copy them from the jar's files, or delete a file to
get the new default.

New settings are added to `config.yml` at startup after an update, with their comments. Your own lines are not changed,
and the file from before is kept next to it as `config.yml.bak-<date>`. One
setting is left for you to add: `upgrades.pay-from-sacks`, because it changes what upgrades cost.

## Storage

SQLite by default, or MySQL. Several servers can share one MySQL database:

- A sack's rows in the database are the truth. Every change is applied in SQL as an amount to add or
  subtract, and a withdrawal only commits if the row still holds enough. Two servers can't both spend the
  same items.
- Items are only handed to the player after the database has taken them out. Anything that doesn't fit, or a
  player who logged out or switched profile meanwhile, goes back into the sack.
- Pickups are written every `pickup.flush-seconds` (3 by default) and when the player leaves, so mining
  doesn't cost a database write per block. A server crash loses at most those last seconds of pickups.

## PlaceholderAPI

`%royalsacks_amount_<item>%`, `%royalsacks_capacity_<item>%`, `%royalsacks_tier_<sack>%`,
`%royalsacks_stored_<sack>%`, `%royalsacks_pickup%`. Item ids keep their namespace:
`%royalsacks_amount_ecoitems:enchanted_wheat%`.

## API

`com.mystipixel.royalsacks.api.SacksApi` has static methods using JDK and Bukkit types only, so other plugins
can call them by reflection:

- `int deposit(Player, ItemStack)`: stores as much of the stack as fits and returns how many went in.
- `int pickup(Player, ItemStack)`: the same, but only when the player has auto-pickup on, with the action bar.
  RoyalMinions uses it when a player collects from a minion.
- `long amount(Player, String itemId)`: what the player's current sacks hold, or -1 if not loaded.
- `String itemId(ItemStack)`: the sack item id a stack counts as, or null.
- `long room(Player, String itemId)`: how many more fit, or -1 if not known.
- `String scope(Player)`, then `CompletableFuture<Boolean> take(Player, String scope, String itemId, long amount)`:
  removes exactly that many from the sack in the database, or nothing; true once removed (main thread). The
  caller then owns the items. `putBack(UUID owner, String scope, String itemId, long amount)` returns them to the
  same sack, ignoring its size, if the caller can't use them.

## Building

```
mvn clean package      # -> target/RoyalSacks.jar
```

Needs JDK 25 (paper-api 26.2 is compiled for it).

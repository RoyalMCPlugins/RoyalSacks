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
  `/sacks pickup off` (remembered across servers sharing a database).
  Drops that eco pushes straight into the inventory (Telekinesis) go to the sack too.
- **Taking items out.** In a sack, left-click an item for one stack, right-click to fill the inventory.
- **Putting items in.** "Put inventory into sacks" in the menu, or `/sacks insert [sack]`, moves every stack a
  sack holds from the inventory into it.
- **Selling.** With RoyalBazaar (a version that sells from storage), "Sell sacks now" in the menu, "Sell this
  sack" in a sack, or `/sacks sell [sack]` sells the contents to the Bazaar's buy orders. The Bazaar runs its
  usual checks (permission, Ironman, frozen items...); what it can't sell stays in the sack.
- **Sizes.** Every item in a sack holds up to the sack's size (Small holds 2,240 of each). Bigger sizes are
  bought in the sack's menu with coins (Vault) and items from the inventory. A first size with no cost is
  free for everyone; the shipped Small size is.
- **EconGuard.** Optional. With [EconGuard](https://github.com/RoyalMCPlugins/EconGuard) installed, coins paid for
  bigger sacks are reported to it as `sacks/upgrade`, and given back ones as `sacks/upgrade-refund`. Sack sales
  are in its ledger too, as `bazaar/sell`, because RoyalBazaar reports every sale it makes.
- **Per profile.** With RoyalSkyblock and PlaceholderAPI, each profile has its own sacks, the same way
  RoyalWardrobe scopes wardrobes. A player with no active profile has no sacks, so nothing moves into or out
  of an Ironman profile.
  RoyalSacks follows RoyalSkyblock's profile and coop events (RoyalSkyblock dev builds and later):
  - a new profile's sacks are read as soon as the player switches to it;
  - a switch the player asks for waits while a withdrawal or upgrade is still saving;
  - a coop member paid out on leaving gets their sacks for that coop, sizes included, on the profile they land on;
  - with forfeit coop rules, a member who claims a former member's things gets that member's sack contents,
    and contents nobody claims in time are deleted;
  - a deleted profile's sacks are deleted (former coop members keep theirs until their payout).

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
| `/sacks pickup [on\|off]` | `royalsacks.use` | Toggle auto-pickup |
| `/sacks insert [sack]` | `royalsacks.use` | Move inventory items into sacks |
| `/sacks sell [sack]` | `royalsacks.use` | Sell sack contents on RoyalBazaar |
| `/sacks reload` | `royalsacks.admin` | Reload config, messages, menus and sacks |
| `/sacks admin give <player> <item> <amount>` | `royalsacks.admin` | Add to a player's current sacks (ignores size) |
| `/sacks admin take <player> <item> <amount>` | `royalsacks.admin` | Remove from a player's current sacks |
| `/sacks admin view <player>` | `royalsacks.admin` | List what a player's current sacks hold |

## Files

| File | Holds |
|---|---|
| `config.yml` | storage, per-profile placeholder, pickup settings |
| `sacks/*.yml` | one sack per file: display name, icon, items, sizes and their costs |
| `menus.yml` | menu layout and text |
| `messages.yml` | chat text |

An item may be in one sack only; a second sack listing it logs a warning and skips it.

The plugin never rewrites `sacks/` or `menus.yml` once they exist, so after an update new default items and
menu buttons (such as Insert and Sell) don't appear on their own. At startup it logs which default items are in
none of your sacks and which buttons your `menus.yml` lacks; copy them from the jar's files, or delete a file to
get the new default.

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

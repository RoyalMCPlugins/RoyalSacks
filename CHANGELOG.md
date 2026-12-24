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


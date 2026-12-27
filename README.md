# RoyalSacks

Sacks that collect materials as players pick them up, so they don't fill the inventory. `/sacks` shows what is stored, takes it out and sells bigger sizes.

- Five sacks included: Agronomy, Mining, Combat, Foraging and Fishing. Each is a file you can change.
- Pickup can be switched off for everything, one sack or one item.
- Optional compacting of full sets into another item.
- Players can sell from their sacks with RoyalBazaar.
- SQLite or MySQL, and separate sacks per profile with RoyalSkyblock.

## Requirements

Paper 26.2 or newer and Java 25. Vault with an economy plugin is needed only for sizes that cost coins.

## Documentation

https://royalmcplugins.github.io/plugins/royalsacks/

Setup, sack files, commands, placeholders and storage.

For developers: [SacksApi](https://royalmcplugins.github.io/plugins/royalsacks/#for-developers) and [all plugin APIs](https://royalmcplugins.github.io/developers/).

## Download

https://github.com/RoyalMCPlugins/RoyalSacks/releases

## Building

Needs JDK 25 and Maven.

```bash
mvn clean package
```

The jar is `target/RoyalSacks.jar`.

## License

MIT, see [LICENSE](LICENSE).

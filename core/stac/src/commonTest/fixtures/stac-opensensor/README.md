# stac-opensensor fixtures

Copied byte for byte from [walkthru-earth/stac-opensensor](https://github.com/walkthru-earth/stac-opensensor)
at commit `e9981360c2229a98d5659ef0038a3b6114953f73` on main, the v0.1.0 profile with the #16 display hints, except
the two I2 Items below. Renew every file from the same commit when the pin moves.

The app checks two File Item forms under the v0.1.0 URLs, chosen by the Item's `parent` link (`ItemForm` in
`FileItems.kt`). I1, parent `../../../collection.json`, is the Item `scripts/canonical.mjs` builds at 83787768,
e9981360 and 204365f9, identical bytes at all three, so `item-fixed.json` and `item-moving.json` are I1. I2, parent
`../catalog.json` with the data asset `title` and `description`, is the Item it builds at
`dbcc4a41050c13460b0f7c129f6e66f6e74c52be`. `item-fixed-i2.json` and `item-moving-i2.json` are the same two example
paths copied byte for byte from that commit, stac-opensensor #34, whose PROFILE.md "File Item forms" calls I1 the
earlier form and I2 the current one. The two Items are the same bytes at 7af9be2, where I2 first appeared. Everything
else here stays at e9981360.

| File here | Path in stac-opensensor |
| --- | --- |
| `item-fixed.json` | `examples/thing=3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13/year=2026/month=10/day=24/data_1300_0f3a9c2e5b7d41e8a6c3f0b2d9e4a713_2881-2970-0.json` |
| `item-moving.json` | `examples/thing=7c1e4b9a-3d52-4f86-a0b7-e9d2c5f81a46/year=2026/month=10/day=24/data_0815_5e9d0c7b31a84f62b8d47a10c3e6f295_412-487-0.json` |
| `item-fixed-i2.json` | the `item-fixed.json` path at commit dbcc4a41 |
| `item-moving-i2.json` | the `item-moving.json` path at commit dbcc4a41 |
| `collection-fixed.json` | `examples/thing=3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13/collection.json` |
| `collection-moving.json` | `examples/thing=7c1e4b9a-3d52-4f86-a0b7-e9d2c5f81a46/collection.json` |
| `rows-fixed.json` | `fixtures/thing=3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13/data_1300_0f3a9c2e5b7d41e8a6c3f0b2d9e4a713_2881-2970-0.rows.json` |
| `rows-moving.json` | `fixtures/thing=7c1e4b9a-3d52-4f86-a0b7-e9d2c5f81a46/data_0815_5e9d0c7b31a84f62b8d47a10c3e6f295_412-487-0.rows.json` |
| `owner-fixed.json` | `fixtures/thing=3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13/owner.json` |
| `owner-moving.json` | `fixtures/thing=7c1e4b9a-3d52-4f86-a0b7-e9d2c5f81a46/owner.json` |
| `footers/` | `footers/m5stack-cores3.json` and `footers/waveshare-esp32-s3-sim7670g.json` |
| `templates/` | `templates/`, the two board templates the footers name. Git keeps their bytes (`-text`) |
| `footer.json`, `profile.json`, `schema.json` | `json-schema/` |

`ProfileExampleTest` rebuilds the Items in both forms from the same rows, `ThingCollectionsTest` rebuilds the Collections
from the owner config, the template, the footer and the Items, and both compare them with the examples
as JSON values.

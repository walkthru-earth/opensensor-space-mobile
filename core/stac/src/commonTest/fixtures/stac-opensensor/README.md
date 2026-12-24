# stac-opensensor fixtures

Copied byte for byte from [walkthru-earth/stac-opensensor](https://github.com/walkthru-earth/stac-opensensor)
at one commit, `3e0b05687dfab94c673f75c763667bed745d9a9f`, under the v0.1.0 URLs. Renew every file from the same commit when the pin moves.

| Files here | Path in stac-opensensor |
| --- | --- |
| `spec/examples/` | `examples/`, the Collection and the one File Item of the three example Things |
| `spec/fixtures/` | `fixtures/`, the `owner.json` of each Thing and the rows of its one file |
| `spec/fixtures/golden/` | `fixtures/golden/`, one Parquet data file for each example board and its expected Item. The values are synthetic. Git keeps the bytes (`-text`) |
| `spec/footers/`, `spec/templates/` | the same paths, the footer of each board and the template it names. Git keeps the template bytes (`-text`) |
| `footer.json`, `profile.json`, `schema.json` | `json-schema/` |

`ProfileExampleTest` rebuilds the Items from the rows, and `ThingCollectionsTest` the Collections from the owner
config, the template, the footer and the example Item. `GoldenFileTest` reads the golden Parquet files and builds their
Items. All three compare them with the copied files as JSON values. The
firmware's own Collection cases (`tools/fixtures/stac/collection_cases.json`) run in the JVM test
`FirmwareCollectionCasesTest`.

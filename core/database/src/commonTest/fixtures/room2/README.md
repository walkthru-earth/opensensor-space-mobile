# Database files written by Room 2

Every row is invented (`Room2Rows`), no file comes from a phone. The app at commit `40de8d37` wrote them with
Room 2.8.5, androidx.sqlite 2.6.2 and the bundled driver, in WAL mode as on a phone, on the JVM.

| Folder | What it is |
| --- | --- |
| `closed/` | `Room2Rows.FIRST`, then a normal close |
| `stopped/` | The same file after `Room2Rows.SECOND`, copied while the app had it open. Those rows are only in `opensensor.db-wal` |

`Room2FilesTest` opens copies of them. Do not write them again with a newer Room.

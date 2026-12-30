# WHO growth standard tables in this module: source and licence

The rows inserted by `sp_mamba_dim_nutrition_who_wflh.sql` are the weight-for-length and
weight-for-height tables of the WHO Child Growth Standards (2006). They are **not** covered by the
licence of the module around them.

| | |
| --- | --- |
| Copyright holder | World Health Organization |
| Licence | GPL-3, as declared in the source package's `DESCRIPTION`. Full text in [`LICENSE`](LICENSE) |
| Source | R package `anthro`, <https://github.com/WorldHealthOrganization/anthro>, folder `data-raw/growthstandards` |
| Version | 1.1.0.9000; the same files are in commit `b776d8a12b1c97369c748b561159fd2ec4f4db58` |
| Fetched | 27 September 2026 |

| Source file | SHA-256 |
| --- | --- |
| `wflanthro.txt` | `ad470cf41b147bd2a16026e57fd17968df7bf746b9f0bf2ff85df95239643778` |
| `wfhanthro.txt` | `0050d31041c2f7d4f8a34f27e8066fd73a24806835b9e4a0de1a7ee46d54d582` |

Only the format was changed, by LiberiaEMR (IntelliSOFT Consulting), on the date above: tab-separated
text became SQL `INSERT` rows, sex `1` and `2` became `M` and `F`, and the two files share one table.
No value was changed, added or left out.

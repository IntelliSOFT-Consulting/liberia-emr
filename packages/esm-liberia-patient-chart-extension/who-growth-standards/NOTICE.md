# WHO growth standard tables: source and licence

The JSON files in this folder are data tables of the WHO Child Growth Standards (2006). They are
**not** covered by the licence of the package or repository around them.

| | |
| --- | --- |
| Copyright holder | World Health Organization |
| Licence | GPL-3, as declared in the source package's `DESCRIPTION`. Full text in [`LICENSE`](LICENSE) |
| Source | R package `anthro`, <https://github.com/WorldHealthOrganization/anthro>, folder `data-raw/growthstandards` |
| Version | 1.1.0.9000, commit `b776d8a12b1c97369c748b561159fd2ec4f4db58` |
| Standard | WHO Multicentre Growth Reference Study Group, *WHO Child Growth Standards*, WHO, Geneva, 2006 |

## Files

| File here | Source file | Fetched | SHA-256 of the source file |
| --- | --- | --- | --- |
| `weight-for-age.json` | `weianthro.txt` | 2026-12-30 | `bc15a6a623dd1d5beaeed1497666332aa54bc4ccd15ff9658c487d79694ab77b` |
| `length-height-for-age.json` | `lenanthro.txt` | 2026-12-30 | `709f7a11881451daf7820f022d363d5bdb93746b5361d6bd9218af6ff838e0c2` |
| `head-circumference-for-age.json` | `hcanthro.txt` | 2026-12-30 | `e794e46f06b91223ad2c6435148dc08794a1d75b67613a652c3151201a98bf7c` |
| `weight-for-length-height.json` | `wflanthro.txt` | 2026-09-27 | `ad470cf41b147bd2a16026e57fd17968df7bf746b9f0bf2ff85df95239643778` |
| | `wfhanthro.txt` | 2026-09-27 | `0050d31041c2f7d4f8a34f27e8066fd73a24806835b9e4a0de1a7ee46d54d582` |

SHA-256 of the files here:

| File | SHA-256 |
| --- | --- |
| `weight-for-age.json` | `9e05a18b688c36fbd9f2d347e77be2f4bc4396967e194c1c81d2cc48c7fdcb37` |
| `length-height-for-age.json` | `fee29f323e7ffe7e9ff41de331fc154a304faa18c17b6cfd96f9ba2ecc01f096` |
| `head-circumference-for-age.json` | `75f4cc787eff29995407dec1e73141a2e78643982bf6f2871032fc43f23182ec` |
| `weight-for-length-height.json` | `7587c30efede97ae23a9ac0bb723ad9e09a5a1dbb74b94deef94655482e90b9b` |

## What was changed

Only the format, by LiberiaEMR (IntelliSOFT Consulting), on the dates above. No value was changed,
added or left out.

- Tab-separated text became JSON, one row per line, without the header row.
- Sex `1` and `2` became `M` and `F`.
- The weight-for-length and weight-for-height files were joined, with their `L` or `H` column first.

Columns: sex, age in days, L, M, S (and `L` or `H` in the length/height table); or `L` or `H`, sex,
length or height in cm, L, M, S.

This folder holds data only. Code that reads the tables is outside it. In a built package each table
is a file of its own, `who-growth-standards.*.js`, beside a copy of this notice and of the licence.

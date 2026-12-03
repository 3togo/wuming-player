# Spider JAR watch

A provider can replace its spider JAR without changing the configuration URL.
`scripts/depot/jar_watch.py` records structural snapshots and compares versions so
maintainers can see which class names, ABI entries and native-library digests
changed. It does not execute the artifact, prepare guarded code, load a DEX,
start a scheduler or sign in to a provider.

## Usage

```sh
# Follow the top-level spider from a strict JSON configuration.
python3 scripts/depot/jar_watch.py --config https://example.invalid/tv.json --label source

# Inspect a downloaded artifact, or resolve a relative spider from a local JSON file.
python3 scripts/depot/jar_watch.py --jar ./spider.jar --label source
python3 scripts/depot/jar_watch.py --config-file ./config.json --label source

# Print JSON without writing history or reports.
python3 scripts/depot/jar_watch.py --jar ./spider.jar --no-save --json

# Import prepared artifacts already retained by the desktop client.
python3 scripts/depot/jar_watch.py --cache --label prepared-source
```

Choose exactly one input mode. `--config` accepts HTTP(S); relative spider URLs
use the final configuration URL after redirects. `--config-file` resolves relative
spider paths against that file's directory. Configurations must be valid JSON;
encrypted or comment-bearing configuration formats require a decoded JSON input.
Declared MD5 or SHA-256 pins must be complete hexadecimal digests and are checked
before any history is recorded. Unsupported or malformed declarations fail rather
than being treated as an absent pin.

Exit codes are `0` for a baseline or no newly observed artifact change, `10` for a
new change, `2` for unavailable/invalid input or a state/output error, and `3` for a
digest mismatch. HTTP 403, an HTML error body and a failed download give **no
verdict**. They do not establish that the artifact is unchanged. The watcher does
not bypass provider access controls; use an already downloaded artifact or the
client's existing prepared cache when appropriate.

## What a snapshot records

- Container SHA-256 and byte size, plus a digest of ZIP entry names and sizes.
- Bundled ABI directories and the full SHA-256 of each bundled native library.
- Class count and a digest of the complete set of defined class names.
- CatVod class names and cloud-drive name candidates, identified heuristically.

For DEX, definitions are read through `class_defs`, `type_ids` and `string_ids`;
a name merely referenced by code is not counted as a defined class. The inspector
supports ordinary little-endian DEX versions 035, 037, 038, 039 and 040; unsupported
formats or malformed inspected tables give no verdict. This is a table inspector,
not a full DEX verifier. It does not validate bytecode. See the
[Android DEX format](https://source.android.com/docs/core/runtime/dex-format).
Prepared class JARs use their `.class` entry names; mixed containers include both.

Cloud-drive candidates include names associated with Ali, Quark, UC, Baidu,
Tianyi, 115, PikPak and OpenDrive. Obfuscated, parser and merge-package names are
grouped in the cache summary, but name churn does not prove a particular code
transformation or behavior change. Matching class names do not imply matching
implementations. A container with unchanged class names may still have changed
bytecode, resources or runtime data.

Inputs are bounded to 64 MiB per artifact or inspected native entry, 128 MiB total
expanded ZIP size, 100,000 ZIP entries and 20,000 defined classes. Configuration
bodies are limited to 2 MiB. Oversized input is rejected, not silently truncated
into a partial snapshot. `--timeout` sets a positive, finite HTTP socket timeout;
it is not a total runtime deadline. No archive entries are extracted or executed.
URL user information, paths and signed query strings are omitted from stored and
printed source locators.

## History and reports

By default history is under `~/.local/state/wuming/jar-watch/<label>.json`, with
unique report directories under `~/.local/state/wuming/jar-watch/reports/<label>/`.
Override these with `--registry` and `--out`; neither writes into the repository
by default. `--no-save` prints the comparison without writing either history or
reports. `--json` prints one snapshot, or an array in cache mode.

History uses format version 1. Corrupt or unsupported registries are preserved
and reported as errors; choose another label or registry rather than overwriting
an earlier file. Updates use an atomic replacement. A per-label lock rejects
overlapping writers; a second run should retry later. If a process is killed and
leaves `<label>.lock`, confirm that no watcher still owns it before removing that
empty lock directory. Reports from earlier runs are not overwritten, including
runs in the same second.

Generated reports may contain proprietary class names. Keep them local; review
and sanitize any report deliberately selected for publication. The tool never
adds artifacts or reports to Git.

## Prepared-cache comparisons

`--cache [PATH]` defaults to the desktop client's
`~/.cache/tvbox-desktop/guarded-spiders` directory. It reads `prepared-*` entries
without rerunning preparation. Metadata modification time supplies the observed
ordering, not the provider's publication time. `--abi` selects one ABI; otherwise
the ABI covering the most distinct source/prepared versions is selected. One
history label belongs to one ABI and input mode, so use a new label when switching.

The declared prepared-JAR digest and class count are verified. When runtime
assets are present, their declared digests are checked too. Source-package,
preparation-format, guard-data and native-library changes remain visible even
when the prepared JAR bytes match. These are comparisons of cached preparation
outputs, not an independent verification of the original source package.

Cache scans merge newly discovered observations into chronological history,
deduplicate identical preparation identities and compare adjacent versions.
Repeating a scan with no new identities returns `0` and leaves history/reports
unchanged; discovering multiple differing versions on the first scan returns `10`.
All selected entries are validated before any report or history update. `--verbose`
prints every difference bullet instead of grouped class-name changes.

## Relation to existing tools and validation limits

`PluginBatchDownloader.kt` downloads configurations and JARs, `PluginAnalyzer.kt`
scans provider patterns, and the desktop `--fingerprint-spider-artifact` command
produces an artifact fingerprint. This maintenance CLI adds persistent history
and comparisons without building or running the desktop client. It reuses the
depot tooling's URL normalization and atomic JSON writer.

Structural changes identify things to inspect. They do not establish login,
quota, transfer or playback compatibility. Those behaviors still need separate
checks against the applicable provider and account.

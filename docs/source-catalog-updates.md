# Source catalog updates

The public player can install a data-only source catalog. On Android, open the catalog
updater and choose **Update player catalog**, or open the player and choose
**Settings → Depot Sources → Import sources → Import source catalog**. Choose an
import mode, then reopen Depot Sources and choose a source. The Android updater can also
save the file using the system document picker where available.

Depot Sources on Android and the VOD source selector on desktop show the installed
catalog version. The version is a 12-character fingerprint of the catalog file.
It applies to existing catalogs and changes when the file changes. Installing a
catalog leaves the player APK version as it was.

The modes apply to the imported catalog. Previously saved player sources and
their settings remain available in all modes.

| Mode | Result |
| --- | --- |
| Replace imported catalog | Use the incoming catalog and show built-in sources. |
| Replace catalog and hide built-in sources | Use the incoming catalog and hide built-in presets from catalog browsing. |
| Append missing entries | Add new sources, links and channels while keeping existing entries. |
| Append missing entries and update matches | Add new entries and use incoming details for matching imported entries. |

Both append modes retain the existing built-in visibility setting and keep
entries absent from the incoming file. The catalog version identifies the
resulting catalog, which may differ from the updater’s input catalog.

On desktop, install the same JSON file and reopen the player. The default mode
is `replace`. The other `--catalog-mode` values are `replace-hide-built-ins`,
`append`, and `append-update`.

```sh
./gradlew-safe :desktop:run --args='--import-source-catalog /path/to/source-catalog.json'
```

When a saved source matches an imported URL, its name and usage data are retained.
A failed import keeps the last usable file. The imported catalog
lives in app data and survives in-place player upgrades, including updates to
the public Android APK under its existing application ID. Clearing app data or
uninstalling the player removes the Android catalog.

The old private player uses a separate Android package and retains its own accounts,
settings, and history. Importing a catalog does not transfer them. Use the
separate provider credential backup for supported sign-ins. The existing settings
restore replaces its supported library tables, so use it only for an intended full
restore. Keep the old private player installed while verifying data you still need.

The format contains a depot, offline links, and one static M3U playlist with
HTTP(S) streams. The catalog is inert until a source is selected. Only import
catalogs you trust. A source requiring a private playback SDK still requires the full
private player.

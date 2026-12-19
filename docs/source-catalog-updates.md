# Source catalog updates

The public player can install a data-only source catalog. On Android, open the catalog
updater and choose **Update player catalog**, or open the player and choose
**Settings → Depot Sources → Import sources → Import source catalog**. Confirm the
import, then reopen Depot Sources and choose a source. The Android updater can also
save the file using the system document picker where available.

On desktop, install the same JSON file and reopen the player.

```sh
./gradlew-safe :desktop:run --args='--import-source-catalog /path/to/source-catalog.json'
```

The catalog adds sources to the bundled list. A saved source with the same URL
keeps its name and usage data. A successful import replaces the previous imported
catalog only. A failed import keeps the last usable file. The imported catalog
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

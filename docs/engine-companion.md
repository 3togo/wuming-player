# Public player with an optional private engine companion

The player starts normally and updates from public HTTPS feeds without a GitHub
token. Ordinary supported media does not require any companion. SDK-dependent
sources use a separately installed private APK; the public player never bundles or loads its vendor SDK code in the player's process.

## Components and identities

| Component | Normal application ID | What it owns |
| --- | --- | --- |
| Public player | `com.wuming.android.tv.publicedition` | UI, accounts, history, imported catalogs, playback and public updates |
| Public player compatibility build | `com.wuming.android.tv.privateedition` | The same public player code under the older private player's installed identity |
| Private engine companion | `com.wuming.android.privateengines` | ForceTech, JianPian, Thunder and TVBus sessions, native payloads and engine caches |

Verification builds add `.verification` to each ID. For local builds without a reserved upload code or legacy identity, enable the public testing
update channel with `-PwumingVerificationUpdates=true`. Normal release builds
use their configured public channel without that testing flag. The companion must have the same
signing certificate as its player. It has no launcher entry or token form. The
plaintext companion APK remains a private distribution. The owner-authorized encrypted
update archives are delivered through the two public update repositories. This
transport change does not resolve the permissions recorded in the
[SDK license review](sdk-redistribution-review.md).

The separate catalog APK imports data into the player's storage. Player updates
retain imported catalogs. It does not provide native engines or transfer accounts
between application IDs.

## Update and migration behavior

Build the player from this public checkout. To update an existing private player
in place, add `-PwumingLegacyPrivateIdentity=true` to the same Gradle build. That
preserves the private application identity, helper suffix, and bird icon and
banner. The build uses SDK-free public source. Keep the installed certificate,
increase the version code and install in place. Do not uninstall or clear data. A normal public
APK installs separately from an existing private package and cannot update it.

For older private players, manually install the first compatible public-code APK;
the old authenticated updater cannot bootstrap itself from the new public feed.
Afterward, player update requests use ordinary public HTTPS without an access token.
New players use `channels/player-<channel>.json`, mirrored in both public GitHub
repositories. Older public players keep a public-only bootstrap feed at
`channels/<channel>.json`, without cross-repository mirror entries they cannot
understand. The existing Gitee fallback remains available to public installations.
The new feed can contain both application IDs: selection checks package ID, mode and ABI,
and still rejects duplicate matches and inconsistent mirrors. Only the established
`3togo/wuming-player` and `3togo/TV-updates` GitHub repository pair is trusted as a
public mirror pair. Existing verification-channel Gitee fallback remains supported.

Before replacing old APK-bundled private catalogs, import the data-only catalog APK
into the existing player's identity. Account retention does not establish that
provider sessions remain authenticated. An installed-device migration needs its
own signing, data-persistence and live-provider checks.

The publisher supports both identities with `--include-legacy-private` and both
public GitHub destinations with `--public-mirror`, for example:

```sh
bash scripts/upload-apks.sh --release --include-legacy-private --public-mirror
```

This production publication command builds all modes and ABIs, checks package,
version and certificate, retains compatibility APKs under distinct filenames,
and verifies both repositories before advancing either feed. Partial selections
leave feeds unchanged. Use only after the installed-app migration checks pass.
The companion and private catalogs are never inputs to this public publisher.

## IPC and lifecycle

The player binds explicitly to the matching normal/testing companion and checks its
certificate and service permission. Android enforces a signature permission on the
service; the companion also restricts requests to the supported player identities.
The versioned Messenger protocol bounds request/reply sizes. It passes provider
configuration in memory without logging it. Native execution and caches remain in
the companion's sandbox and process. Selected configuration/native-library and
torrent HTTP downloads use short-lived signed content-provider leases to the
player's existing HTTP port. This preserves its cookies, proxy and authentication
handling without copying account stores or saving native files in player storage.
Read-only reliable pipes carry bytes straight to companion-owned cache; cancellation
revokes the lease and cancels its network calls.

Native media is returned as a local playback URL. Torrent episode references are
opaque identifiers, not companion filesystem paths. Local torrents are passed by
read-only file descriptor, copied with a size limit into owned engine cache, and
resolved only inside the companion. Expired references ask for an episode refresh.

A bound player's callback Binder owns its requests. Leaving playback cancels its
native fetch; close/disconnect/death releases ownership. Metadata requests are
independent and bounded, so parallel episode expansion does not cancel earlier
requests. A TVBus configuration change restarts only the companion engine process;
its client waits for disconnection and retries once. Service teardown retires that
private process because the supplied JNI HTTP servers have no reliable unload
contract. The player process and account store are not terminated or cleared.

ForceTech ships ARM32 libraries only. Install an ARM32 companion on a device that
supports 32-bit Android processes when that engine is required; the player itself
may remain ARM64. This Android companion does not add native SDK playback on Linux.

## Validation limits

Build, protocol, manifest, signature and payload checks establish source and
packaging behavior. They do not establish live vendor playback, provider permission,
TV navigation, background playback, seeking or installed-app data migration.
Record those checks separately on explicitly authorized devices before claiming
operational validation. Never publish private SDK payloads with public player APKs.

See the [source and packaging validation](engine-companion-validation.md) for the
exact candidate, test counts, APK hashes and untested device behavior.

## Encrypted companion and catalog updates

There are three independent channels. The player checks ordinary public APK feeds.
The optional private companion checks `channels/sdk-companion-<channel>.json` for
its own ABI and package, and `channels/source-catalog-<channel>.json` for data-only
catalog updates. Both use the existing public repository pair. Verification feeds
and ordinary release feeds live on `main`. Each repository automatically
fast-forwards `release/catalog-testing` for previously installed versions.

Install companion version 2 once from the private repository: version 1 has no
archive key or update screen. After that bootstrap, the TV needs no GitHub token
for any of these checks. The archive password exists only in the companion build,
not in player source, player APKs, metadata or public release attachments.

When automatic updates are enabled, normal player startup checks all available
channels without displaying another launcher or credential screen. A new SDK
version produces a notice. Settings / Update SDK companion downloads and verifies
it, then opens Android's installation confirmation. Android may first require
permission to install apps from the companion. It cannot silently install APKs.
Settings also provides an explicit catalog check. Catalog refreshes download,
decrypt, validate and merge automatically, preserving user additions and the
built-in visibility choice. Existing source lists reload when reopened.

For a moved source, publish a new catalog revision with the exact old HTTPS
address in the row’s `previousUrl` and the replacement HTTPS address in `url`.
Use addresses without queries or fragments and keep the original name. The
merged list hides the matching old row. Only moves received from the verified
companion can update saved history. On the next cold start, the player changes
the URL before loading its caches, preserving IDs and settings. A different name,
a different source type or an existing destination leaves history untouched.

ZIP creation uses 7-Zip AES; bounded reading uses Apache-2.0 Zip4j. Each archive
contains exactly one fixed payload. Metadata pins archive and payload hashes and
sizes. Companion APKs additionally require the installed package, a newer version
and the installed signing certificate. Decrypted catalogs stay in companion-owned
storage and are exposed through a read-only signature-protected content provider.
The public player rechecks the catalog hash and format before saving it. SDK and
catalog requests do not claim or stop a playback session.

Only the explicitly named encrypted ZIPs and their metadata belong in a public
companion release. Plain companion APKs, catalogs, archive configuration, signing
keys, account files and private source archives must stay outside public releases.
Device installation, permission flow, cross-app catalog transfer and live SDK
playback require separate device acceptance; a successful build does not establish
those results.

# Engine companion split: source and packaging validation

The public player starts through its normal Home activity and checks public update
feeds without a GitHub token. Optional vendor engines live in a separately signed,
private companion application. The compatibility build preserves an older private
player's application ID; it contains the same public player source.

## Tested candidate

Validation on 2026-12-23 used Ubuntu 26.10, x86_64, OpenJDK 21.0.13.1,
Gradle 9.7.1 and Android SDK 37. The public candidate was based on
`5fdf41d824f6d1d992188f0d0c39a8b40244a4c6`, with tree
`513a80e616c606690d1d7e849c203652bfc3e58d` and binary Git patch SHA-256
`975daae95a3d11e94d4c1f767fd05f44da67defd3d9379f597562f8799cc50d5`.
This report and its link were added afterward. APK filenames record the base
commit; they must not be described as builds of the later documentation commit.

## Results

| Check | Result |
| --- | --- |
| Public mobile ARM64 unit tests | 1,158 tests, one optional local-media skip, no failures/errors |
| Public TV ARM32 unit tests | 1,165 tests, one optional local-media skip, no failures/errors |
| Shared source / playback / design tests | 167 / 338 / 40 tests, one optional original-media skip, no failures/errors |
| Publishing Python tests | 39 passed, including two package identities, distinct retained APKs and paired-publication failure ordering |
| Public and compatibility player builds | Mobile ARM64 and TV ARM32 verification APKs built for both identities, code 671, native Python enabled |
| Android instrumentation | Public TV and private companion test sources compiled; not executed on a device |
| Payload and identity checks | All four player APKs passed removed-SDK scans, expected package IDs, Home launcher and certificate checks |
| Source checks | Public provenance, Java retention inventory/Gradle gate and leanback checks passed |

The update tests select by installed package, mode and ABI, reject duplicate
matches and unrelated download repositories, and verify that HTTP requests send
neither GitHub Authorization nor Cookie headers. Publisher tests use mocked
services; no new release or feed was published during this validation.

## Retained player APKs

These are verification artifacts, not production releases. Their certificate is
`43835468ebb93b20aa34c1fc12775583f1b6b6280ff87826b0ef6b1425a1795b`.
Both engine companion ABIs were built and checked against that same certificate;
the companion is retained privately and is not a public release asset.

| Identity | APK | SHA-256 |
| --- | --- | --- |
| public | `leanback-armeabi_v7a-202612235fdf.apk` | `50cacb797ce31efb8ada14cc6c6c043fb3ebe47cab8f61002423feb85f7a8dd7` |
| public | `mobile-arm64_v8a-202612235fdf.apk` | `96e18b464cb803a513d016bbf2d2cb8e53a02ae9d27f7dbdaa10f0a13685f84a` |
| compatibility | `leanback-armeabi_v7a-202612235fdf.apk` | `0d6448503d9236422f3bd519b4a3a99e4d969c3f01d7c206eda89b124d1262c0` |
| compatibility | `mobile-arm64_v8a-202612235fdf.apk` | `7c3e06baa5e5fb7e892469e911cf3deec6c2ab871c08f640a38a6ff04e4c76f1` |

## Remaining validation

No device was installed, uninstalled, cleared or updated. Cross-UID Messenger and
content-provider execution, native vendor playback, permission prompts, D-pad
navigation, background playback, seeking and an in-place account/catalog migration
remain unverified. The missing optional media fixtures do not represent SDK tests.
ForceTech additionally needs an ARM32-capable device and the ARM32 companion.

Keep the companion and private catalog APK private. Before a public update is
published, verify a matching installed certificate, a higher version code and
preserved data on an explicitly authorized device. A successful build or unchanged
application ID alone does not establish that migration or provider authentication.

## Encrypted update delivery validation

The encrypted SDK and catalog transport was checked on Ubuntu 26.10 x86_64 with
OpenJDK 21.0.13.1, Gradle 9.7.1 and Android SDK 37. Shared design tests passed
56 cases, including 7-Zip AES publication read by Zip4j, archive and payload hash
checks, corrupt cache replacement, mirror fallback, cancellation and invalid
metadata. Source-core passed 168 cases, including the signature-provider URI
contract and existing catalog merge/persistence regressions. Mobile and TV app
unit suites passed 1,158 and 1,165 cases respectively, each with one existing skip.
Both ARM64 player modes assembled with native Python enabled. The shared library,
desktop boundary, lifecycle isolation, Java-retention, glyph and typography gates
passed. Public provenance includes Zip4j's Apache-2.0 publisher POM and artifact
hashes in the Maven inventory.

These checks establish offline behavior and build compatibility. They do not
establish TV D-pad interaction, the unknown-app installation permission flow,
cross-UID content-provider execution, an installed upgrade or live SDK playback.
No device installation or testing was performed for this delivery. Release
attachments record the exact built commits, artifact hashes and final package
inspection results.

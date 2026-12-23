# SDK redistribution review

Reviewed on 2026-12-23. None of the four previously removed SDK engines is cleared
for merging into the public player by the evidence below. This is a release
engineering decision based on the available licenses and provenance, not a claim
that no rights holder could grant permission later.

The requested outcome is public player updates that do not require a GitHub token.
The existing public player already supports public update feeds. Restoring these
engines would require permission for their complete runtime payloads, not merely
confirmation that they contain no account data.

## Artifact identity and scope

The authoritative SHA-256 values and historical source URLs are in the four
`removedArtifacts` entries in [the bundled-artifact inventory](public-third-party-inventory.json).
All four local AARs were rechecked against the Git blob identities returned by
GitHub for `FongMi/TV` commit `f9db62624d97a6593180ac0ac8b6d197375ceb3f`.
All four match. This confirms their upstream copies, not their redistribution rights.

The review inspected each AAR and nested `classes.jar` for license/notice files,
the four module trees at that commit, the current upstream tree at
`57c74c1a87445b382e1bb388510ca4a72fd64cc4`, and the upstream license documents.
No license/notice files were found in the four AARs or nested JARs. The historical
modules contain Java adapters and native binaries, but no C/C++/assembly/Rust
source for those native engines. The current Thunder module still includes native
binaries; no SDK-specific license files were identified in the current module tree.
This inspection did not execute, decompile or certify the security of the SDKs.

## Decisions for each engine

| Engine | Upstream evidence | Decision and missing evidence |
| --- | --- | --- |
| ForceTech | [Pinned module](https://github.com/FongMi/TV/tree/f9db62624d97a6593180ac0ac8b6d197375ceb3f/forcetech) contains ARM32 `libmitv.so`, `libp2p.so` and `libp3p.so`, plus Java adapters. No SDK-specific grant or matching native source was identified. | Keep excluded. Need the rights holder's terms for the exact native payloads and a distribution route compatible with the player. |
| JianPian | [Pinned module](https://github.com/FongMi/TV/tree/f9db62624d97a6593180ac0ac8b6d197375ceb3f/jianpian) contains the Java JNI facade and ARM32/ARM64 `libjpa.so`. No SDK-specific grant or matching native source was identified. | Keep excluded. Need the rights holder's terms for `libjpa.so` and a compatible distribution route. |
| Thunder | [Pinned module](https://github.com/FongMi/TV/tree/f9db62624d97a6593180ac0ac8b6d197375ceb3f/thunder) contains Java wrappers and ARM32/ARM64 `libxl_stat.so` and `libxl_thunder_sdk.so`. [The loader](https://github.com/FongMi/TV/blob/f9db62624d97a6593180ac0ac8b6d197375ceb3f/thunder/src/main/java/com/xunlei/downloadlib/XLLoader.java) calls these native libraries. No SDK-specific grant or matching native source was identified. | Keep excluded. Need Xunlei's applicable permission for these binaries and a compatible distribution route. Other products named Thunder are not license evidence for this engine. |
| TVBus | [Pinned wrapper module](https://github.com/FongMi/TV/tree/f9db62624d97a6593180ac0ac8b6d197375ceb3f/tvbus) loads a separately supplied native engine. [BinStream's pinned license](https://github.com/binstreamio/tvbus.android/blob/98190fd679e2542f2cd7dc5d9ac786383272e8d7/LICENSE) limits free standard-edition use to individual developers, requires separate Android/iOS authorization, and restricts rebranding. Its [vendor tree](https://github.com/binstreamio/tvbus.android/tree/98190fd679e2542f2cd7dc5d9ac786383272e8d7) contains native prebuilts without matching engine source. | Keep excluded. Need an exact version/payload match, applicable redistribution authorization and confirmation that the combination can be distributed with this player. |

## Why the parent repository's GPL label is insufficient

FongMi/TV has a [GPLv3 root license](https://github.com/FongMi/TV/blob/f9db62624d97a6593180ac0ac8b6d197375ceb3f/LICENSE.md).
The same license text is present at the current revision inspected. That is relevant
to its own source code, but does not establish that the repository owner can
relicense third-party native engines or that their corresponding source is available.

GPLv3 sections 1 and 6 address corresponding source for distributed object code,
and section 10 prohibits additional restrictions on recipients' licensed rights.
The Java wrappers do not provide the native engine source. No applicable exception
or permission resolving these gaps was found. The TVBus terms need separate review;
free use by an individual is not itself confirmation of unrestricted redistribution
inside a GPL application.

Search results pointing to third-party mirrors, app privacy policies, the unrelated
MIT-licensed JianpianDownloader Python tool, or a desktop/JavaScript Thunder SDK
were not treated as grants for these exact Android native binaries. No rights
holder was contacted or represented as having approved this project.

## Effect on implementation and updates

No SDK, adapter, native loader or private repository history is imported by this
review. The existing SDK exclusions and public provenance gate remain in force.
The private distribution register is not promoted to public permission.
No new APK or update feed is published by this documentation change.

Public hosting can remove download authentication only for payloads approved for
that hosting. Merging a subset of approved engines, if any become available later,
would not authorize publishing an APK that still contains the unresolved engines.
Separate public/private Android application IDs also still require matching APKs
for in-place updates; merging source alone does not change installed identities.

A future engine merge must record its exact licensed version, applicable permission,
required notices and source obligations, then validate the affected routing, loading,
cleanup and supported Android ABIs. Unresolved engines must remain excluded.

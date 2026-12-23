# Distribution: Google Play and F-Droid

Two channels, two signing identities, one reproducibility contract. Read this before touching release
signing, `packaging`/`ndk` config, Git LFS, or anything that changes release-APK bytes.

## The two channels

| | Google Play | F-Droid |
|---|---|---|
| Artifact | AAB (`bundleRelease`) | universal APK (`assembleRelease`) |
| Built by | us | **F-Droid's buildserver, from source** — then byte-compared against ours |
| Shipped bytes | Google's (Play App Signing re-signs) | **ours**, verbatim |
| Key | `knit-upload.jks` (upload key only) | `knit-dist.jks` (distribution key) |
| Native symbols | yes (default on the `bundle*` path) | no |

Play App Signing means the Play-installed app carries a certificate we do not hold, so a Play install and
an F-Droid install can never share a signature. That is unavoidable and fine — but it makes the *off-Play*
signature worth protecting, because one distribution-key-signed APK serves GitHub Releases, F-Droid,
direct sideload, **and Knit's own offline app-share** (`ui/invite/ShareApk.kt`). A phone handed Knit over
the mesh can still take an in-place update from F-Droid. That property is the whole reason we use
F-Droid's `Binaries:` + `AllowedAPKSigningKeys` flow instead of letting F-Droid sign with its own key.
(Only a single-APK install shares its own APK unchanged. A Play install is split, so `ApkMerger` merges its copy and
re-signs it with a per-install P-256 key, `ShareSigningKey`; a phone installed from that copy updates only from the
phone that made it.)

`AllowedAPKSigningKeys` pins the distribution certificate publicly in fdroiddata. A v2-only install rotates in place on
API 28+ through a v3 lineage, but the F-Droid client never offers an update indexed under a new signer. ADR
2026-11.spw6 (Proposed, amended 2026-12-04) would rotate `knit-dist` to an offline P-384 key in two steps. Step 1 uses
apksigner's default v3.1 rotation, which F-Droid indexes under the old key and which rotates API 33+ phones. Step 2
moves every phone to a v3.0 lineage once F-Droid indexes lineages, or earlier on a break or a leak. **Until that ADR is
decided, the key stays put:** releases are signed with `knit-dist.jks` alone.

**Peer updates add a second reason the off-Play key matters** (ADR 2026-11.29m7). Two `knit-dist` phones in range can
trade a newer build over Direct transfer and Knit installs it over itself (`update/`), which only works while both
carry the same certificate; a debug build trades only with builds from the same machine's debug key, and a Play
install never takes part. The feature's manifest (`app/src/peerUpdate/AndroidManifest.xml`:
`REQUEST_INSTALL_PACKAGES`, `UPDATE_PACKAGES_WITHOUT_USER_ACTION`, the install-status receiver) is added only where
`BuildConfig.PEER_UPDATE` is on: every APK by default, debug, shipped and slim (the ADR's 2026-11-30 amendment), off
under `-PpeerUpdate=false`, and **never a bundle** (`bundleRequested`), since Play forbids an app updating itself
outside Play. So the F-Droid build declares `REQUEST_INSTALL_PACKAGES`, which its reviewers may question, and a release
APK must be built in a Gradle invocation of its own, never beside a `bundle*` task, or it ships dark: `release.yml`'s
APK check refuses a full or slim APK without that permission. After a peer update the installer of record is Knit
itself, which `legal/InstallSource` reads as `PEER`.

## The reproducibility contract

F-Droid rebuilds the tagged commit on their buildserver and byte-compares against the APK on our GitHub
Release. Anything that makes the output a function of *the build machine* breaks it.

**Verified end-to-end for 2.2.0 (2026-07-21).** A fully clean build (52/52 tasks, no cache) inside
`registry.gitlab.com/fdroid/fdroidserver:buildserver`, invoked the way fdroidserver does it
(`cd app && gradle assembleRelease` via F-Droid's `gradlew-fdroid` shim), produced an APK byte-identical
to the host build: `sha256 ec688988f95493c8f662d42a058f20741c1c700e64c9e099d76b1dd8b798366f`. Different
machine, different Android SDK install, F-Droid's own Gradle distribution, fresh Maven downloads, and no
`.git` present. AGP already normalizes zip entry timestamps to `1981-01-01`, and R8, resource shrinking,
and baseline-profile generation all proved deterministic.

Notes on that image: **Debian 13 (trixie), JDK 21 is the default**, `git-lfs` is **not** installed (hence
no LFS on the release path, below), and the `fdroid` CLI is absent — it is the build environment, not the
tooling.

## Running the real `fdroid build` locally

`fdroid build` needs no merge request and no GitLab account. It also verified byte-identical output
(`ec688988…`, same hash as above) *after* fdroidserver applied its own source rewrites, which is the
result that actually matters for `Binaries:`. Recipe, in the buildserver image:

1. `apt-get install -y fdroidserver` (2.4.2 in trixie), then **overwrite
   `/usr/lib/python3/dist-packages/gradlew-fdroid` with `/usr/local/bin/gradle`**. The Debian package
   ships an old *shell* shim with a hardcoded hash table that stops well before the Gradle this repo
   pins and dies with `No hash for gradle version <ver>`; the image's *Python* shim fetches the live
   transparency log, so it tracks whatever `gradle/wrapper/gradle-wrapper.properties` names. This is a
   packaging skew, not an F-Droid limitation — but it does mean **a wrapper bump must land on a
   *released* Gradle**, never an RC/nightly, or the shim has nothing to verify against.
2. `git config --global --add safe.directory '*'` — the container is root and the source mount is not;
   without it the clone fails with a bare `Git clone failed`.
3. `fdroid init` in a work dir, **then `git init` + commit the metadata**. `fdroid build` derives
   `SOURCE_DATE_EPOCH` from the app checkout and falls back to *the metadata repo's* git log; with no git
   there it crashes in fdroidserver itself (`TypeError: str expected, not NoneType`). Real fdroiddata is a
   git repo, so this only bites local testing.
4. Point `Repo:` at the local checkout and `commit:` at a SHA to test unpushed/untagged work.
5. `fdroid build <appid>:<vercode> -v -t --scan-binary` (local is the default; `--server` opts into the VM).

What fdroidserver does to the source before building — all confirmed harmless here, but worth knowing:
strips the entire `signingConfigs` block and every `signingConfig =` line from `build.gradle.kts`, removes
debuggable flags, writes `local.properties`, and **deletes `gradlew`, `gradlew.bat` and
`gradle-wrapper.jar`** so its own shim is always used. Our output is unaffected because the signing config
is credential-conditional and contributes nothing without creds — keep it that way.

Also verified: `fdroid scanner` reports **0 problems** (the ~32 MB `.tflite` blobs are not flagged), the
dexdump non-free-class scan and extra-signing-block scan are clean, and `UpdateCheckData` correctly reads
`knit.versionCode`/`knit.versionName` out of `gradle.properties`. `Categories` are validated against
fdroiddata's `config/categories.yml` (108 entries) — a bare local repo has no category config, so
`fdroid lint` will call *every* category invalid there; that is a local artifact, not a real failure.
<!-- doc-lint: allow config/categories.yml — fdroiddata's file, not this repo's -->

The scanner runs on every tag since 2.11.0: release.yml's `fdroid-scan` job runs `scripts/fdroid-scan.py` (fdroidserver's
`scan_source` over a copy of the tracked tree, honouring the build entry's `scanignore` / `scandelete`) in the
buildserver image, and `publish` waits on it. The image has no fdroidserver of its own, so the job clones it at a
pinned master commit (`FDROIDSERVER_COMMIT`); fdroiddata runs master, so bump the pin when its scanner gains a rule.
v2.11.0's first fdroiddata build failed on `third_party/emojilib/package.json` ("dependency file without lock") after
release.yml had passed: fdroiddata's 2.11.0 entry carries a `scandelete` for it, and main replaced the file with a
plain `VERSION`. Never vendor a `package.json` (or another manifest) without its lockfile.
<!-- doc-lint: allow third_party/emojilib/package.json — removed on purpose; the history is the point -->
<!-- doc-lint: allow config/categories.yml — a file in fdroiddata, not this tree -->

Four inputs were deliberately de-machine-ified to keep it that way:

- **No VCS stamping.** `buildTypes.release { vcsInfo { include = false } }`. AGP otherwise writes
  `META-INF/version-control-info.textproto` holding the local checkout's HEAD revision — or
  `generate_error_reason: NO_SUPPORTED_VCS_FOUND` when built outside a Git work tree. This was the **only**
  difference (1 entry out of 185, identical APK size) between a host build and a rebuild of the same source
  inside `registry.gitlab.com/fdroid/fdroidserver:buildserver`, and it alone would fail verification.

- **No NDK on the APK path.** `ndkVersion` and `ndk { debugSymbolLevel }` are keyed to the **AAB** path:
  on for any `bundle*` task, off for `assembleRelease`. AGP's strip step degrades *silently* when the NDK
  is absent, which would mean "stripped here, unstripped there". Instead
  `packaging { jniLibs { keepDebugSymbols += "**/*.so" } }` opts out of stripping explicitly on the APK
  path. Measured cost: **+8 bytes** — every shipped `.so` is a third-party release build that upstream
  already stripped, so the strip step was always a no-op.

  The split (rather than one global default) is the whole point: symbols live in the AAB's
  `BUNDLE-METADATA` and never enter an APK, so defaulting them on for `bundle*` costs the APK nothing,
  while `assembleRelease` stays NDK-free and byte-identical on F-Droid's buildserver — which has no NDK,
  and no `ndk:` line in `.fdroid.yml`. **Never make it a global default**; that reintroduces exactly the
  machine-dependent stripping this section exists to prevent. `-Pknit.nativeSymbols=<bool>` overrides
  either way (use `=false` to bundle on a machine without the NDK). Verified after the change: a plain
  `assembleRelease` is entry-for-entry CRC-identical to the published, F-Droid-verified 2.2.2 APK, and a
  plain `bundleRelease` carries symbols with no flag. It became a default because 2.2.2/vc11 shipped to
  Play open testing with **zero** symbols — the flag was simply forgotten.
- **Prebuilt `.so` are shipped verbatim, never stripped.** As of 2.2.2 the APK carries CameraX's
  `libimage_processing_util_jni.so` + `libsurface_util_jni.so` (four ABIs, ~165 KB total) alongside the
  existing LiteRT / SQLCipher / datastore / graphics-path natives — added when the QR scanner moved to
  CameraX (ADR 015). They need no special handling on the APK path:
  `packaging { jniLibs { keepDebugSymbols += "**/*.so" } }` opts every `.so` out of stripping there, so the
  packaged APK bytes are identical with or without an NDK.
  Verified on the 2.2.2 release APK — each `.so` is byte-for-byte the size in the upstream AAR, entry
  timestamps normalized to `1981-01-01`, and all four ABIs present (which the release workflow also checks).
  Any *new* native dependency must additionally be **16 KB-page-aligned** (`readelf -lW` → `LOAD
  align=0x4000`); that requirement is why litert is pinned to 1.4.x and it was re-verified for CameraX.
  **Aligned `LOAD`s are not enough: check `GNU_RELRO` too, on every native bump, not only new ones.** Android 16+
  puts the whole app in page-size compat mode (`pageSizeCompat=256`, `PAGE_SIZE_APP_COMPAT_FLAG_RELRO_NOT_ALIGNED`,
  the "isn't 16 KB compatible" warning) when a `.so`'s RELRO "is not a suffix and its end is not PAGE-aligned" —
  it ends mid-page inside a writable segment. DataStore 1.3.0-alpha03-05 shipped such a
  `libdatastore_shared_counter.so` (RELRO `0xc000+0x1000`, after `.data`), with every `LOAD` at `0x4000`; the
  classic lld layout, where RELRO fills the first `RW` `LOAD`, passes even when its end is only 4 KB-aligned.
  The check that decides it is the device's: install on a `ps16k` emulator and read
  `dumpsys package app.getknit.knit | grep pageSizeCompat` (0 is clean).
- **Every SDK package must exist in F-Droid's transparency log — and resolve in their image.** The
  buildserver image's `sdkmanager` is **F-Droid's own** (25.2.0), which resolves packages from
  [`f-droid/android-sdk-transparency-log`](https://github.com/f-droid/android-sdk-transparency-log), not
  Google's repository. A package Google publishes but that log does not carry simply does not exist there:
  `Warning: Failed to find package 'platforms;android-37.1' / Did you mean 'platforms;android-37.0'?`, exit
  1. That is what `compileSdk { release(37) { minorApiLevel = 1 } }` hit in 2026-08, when the log had
  `platforms;android-37.0` and neither `android-37.1` nor a bare `android-37`: it shipped that way on
  main, the release workflow's `build-fdroid` job caught it at the first tag after the bump (exactly the
  divergence that job exists to find), and `6407e7d` reverted to 37.0. The log caught up — as of
  2026-09-15 the image lists *and installs* `platforms;android-37.1`, `build-tools;37.0.0` and
  `build-tools;36.1.0`, which is why the build pins 37.1 / 37.0.0 again. Two rules from that episode:
  the image's package list **lags** the log's `checksums.json` (`platform-37.2_r01.zip` was in the log
  while the image still stopped at 37.1), so a bump is tested in the image, never read off the JSON; and
  **any `compileSdk`/`buildToolsVersion` bump is mirrored** into `release.yml`'s `sdkmanager` line,
  `.gitlab-ci.yml` and `qodana.yaml`. Check with `docker run --rm
  registry.gitlab.com/fdroid/fdroidserver:buildserver sdkmanager --install "platforms;android-<ver>"
  "build-tools;<ver>"`.
- **No JDK auto-download.** The `foojay-resolver-convention` plugin is deliberately absent from
  `settings.gradle.kts`, and the `toolchainUrl.*` lines are stripped from
  `gradle/gradle-daemon-jvm.properties`. Both would fetch an unpinned JDK from api.foojay.io. Gradle now
  fails loudly instead, and the builder installs JDK 21 (the recipe's `sudo:` block does this).
  `./gradlew updateDaemonJvm` regenerates those URLs — delete them again if you run it.
- **No Git LFS on the release path.** See below.

`dependencyLocking { lockAllConfigurations() }` + `app/gradle.lockfile` is an asset here: it pins every
resolved dependency version, so F-Droid's rebuild resolves exactly what we did. `gradle/verification-metadata.xml`
pins what those versions' bytes are (ADR 2026-10.rysj), so a re-uploaded or tampered artifact fails F-Droid's rebuild
at download, before any byte comparison. Its keyring is committed and key servers are off, so the buildserver
needs nothing beyond the Maven repositories it already reaches.

## No Git LFS for anything the release build reads

`*.tflite` used to be tracked in Git LFS. It is not, and must not be again. F-Droid's buildserver has no
LFS support ([fdroidserver#1190](https://gitlab.com/fdroid/fdroidserver/-/issues/1190), open since 2024),
so a checkout there yields ~130-byte pointer stubs — and `NsfwImageModerator`/`MlTextModerator` both
degrade to allow-all on an unreadable model *by design*. The build would succeed and ship a quietly
unmoderated app that also fails byte-comparison. The `checkModerationModels` task
(`app/build.gradle.kts`, wired into `preBuild`) hard-fails on a stub or a sub-1 MB model so this can never
regress silently.

**The one LFS rule is test-only:** the Compose preview screenshot references
(`app/src/screenshotTest*/reference/**/*.png`, ADR 2026-10.gtmm). No release task reads them, so F-Droid's clone
gets pointer files it never opens. That is measured, not assumed: an `assembleRelease` with every reference
swapped for its LFS pointer — a clean build, as F-Droid runs it — produced the same APK sha256 as a build from
the real PNGs. Keep the `.gitattributes` pattern that narrow. Anything a release task reads, or anything a
`preBuild` dependency checks, stays a plain blob; if a future LFS candidate is a release input, it is a plain
blob too, whatever its size.

## Art that is not GPLv3: sticker packs come from other apps

Knit carries no sticker art of its own beyond the debug build's test pack (`app/src/debug/assets/stickers/fixture/`,
drawn by `scripts/gen-sticker-fixture.py`, GPLv3). Packs reach Knit through the import (ADR 2026-12.xhy9,
`docs/STICKER_PACKS.md`): a generic, documented action any app may call, which names no app. The Knit Kins art (©
Knit Kins, all rights reserved) ships in a separate, private gallery app instead, outside this repository.

The import is behind `-PstickerPacks`, on in every build from 2.15.0 (the ADR's 2026-12-23 amendment). The default
lives in source, so F-Droid's `-P`-free rebuild resolves it on as the release does; on, the build adds
`src/stickerPacks/AndroidManifest.xml` (the exported activity) and nothing else that packages. Turning it off in a
release changes the manifest, so it is a release decision, recorded as an amendment to the ADR.

- **Why not in Knit's APK:** one distribution-key APK serves GitHub, F-Droid, sideload and app-share, and F-Droid
  accepts non-free art only under a licence that allows redistribution (`NonFreeAssets`); all rights reserved is not
  enough.
- **Why Knit's code names no app:** F-Droid labels an app that promotes non-free apps or add-ons `NonFreeAdd`. A link
  to the gallery may live in the Play bundle only (`bundleRequested`, as `peerUpdateBuilt` is split), never in the
  universal APK. Not built yet (roadmap).

## The F-Droid source scanner flagged TensorFlow Lite — and the from-source replacement is broken

**Resolved upstream; kept because the litert decision it explains is permanent.** F-Droid's source scanner
(fdroidserver **master**, which its CI runs — not the older Debian package or a tagged release, whose
scanner is *not* version-catalog-aware and won't reproduce this) resolved the `libs.litert` version-catalog
alias to `com.google.ai.edge.litert:litert` and flagged it as a prebuilt Google-Maven "usual suspect"
(`suss` signature `com.google.ai.edge.litert:litert:(2|1.[34])`), which **hard-failed `fdroid build`**.
The obvious fix — the from-source `de.schliweb:tensorflow-lite-fdroid`
(what `org.fairscan.app` uses) — was tried on-device and **REJECTED**: its from-source TFLite 2.18.0
miscomputes our Detoxify/ALBERT model, saturating every output to a binary `0`/`1` (clean text scores
`1.0` on `severe_toxicity`) so it would block every message. Verified delegate-independent (identical with
XNNPACK on, off, and single-thread); Google's litert scores correctly (`0.00004` clean, `0.957` for real
abuse). It is a fundamental op-level miscompute, not a config knob — `fairscan`'s OCR model happens to
work, ours doesn't. So Knit keeps Google's litert and takes the F-Droid exception:

- **No `AntiFeatures: NonFreeDep` — it was proposed, then dropped.** litert is Apache-2.0 but ships as a
  prebuilt binary F-Droid can't rebuild, so the metadata originally declared `NonFreeDep`. Once the scanner
  signature was corrected upstream (below) there was nothing left to declare, and the block came out during
  the new-app review; the merged fdroiddata file has no AntiFeatures. **Do not add it back** on a litert
  bump within the 1.x line.
- **`scanignore` removed — `(2|1.[34])` was an over-broad false positive on the published 1.x line, and the
  fix went upstream.** We first suppressed the flag with `scanignore: [app/build.gradle.kts]`; reviewer
  linsui asked us to drop it (MR 43609), which left the build red on the scanner. The catch: the *published*
  `litert:1.3.x`/`1.4.x` AAR (byte-checked from `dl.google.com/android/maven2`) is just the plain
  `org.tensorflow.lite` interpreter — the rebranded classic TFLite, 12 classes, Apache-2.0, **zero
  `com.google.android.play` refs**. The `litert/kotlin/BUILD` target that *does* carry the Play coupling
  (`AiPackModelProvider` + `com.google.android.play:ai-delivery`, added in 1.3.0) is real in the source
  tree, but a git tag snapshots the whole monorepo including that in-progress Kotlin API — it publishes as
  **`litert-api:2.x`**, never as `litert:1.3/1.4.x`. The coupling reaches litert only at 2.x, transitively:
  `litert:2.x → litert-api:2.x → ai-delivery`. So `(2|1.[34])` both over-flags the interpreter line *and*
  misses the real carrier `litert-api:2`. Fixed by **`fdroid/fdroid-suss!63`** (signature →
  `litert(-api)?:2`: drop `1.[34]`, add the `litert-api` arm), **merged 2026-07-26**. suss.json regenerated,
  our pinned `litert:1.4.2` stopped matching, and 43609 went green with no `scanignore` — all nine jobs,
  verified 2026-07-31 — and merged. (Even before the fix the shipped APK was clean: we call only
  `org.tensorflow.lite.Interpreter` and R8 strips the rest, so the release dex has zero Play classes
  regardless.)
- **`commit:` is the full 40-char hash**, not the tag (linsui's request — tags are mutable). No `sudo:`
  block either: the buildserver already has JDK 21 selected, so the manual install was redundant. No
  `output:` line either — fdroidserver locates the APK itself, and the review dropped the one we had.
- **`AutoUpdateMode: Version`** (bare, not `Version v%v`). Under `UpdateCheckMode: Tags` the metadata
  schema forbids a format string (`^(None|Version( \+.+)?)$`); `Version v%v` is an `UpdateCheckMode: HTTP`
  construct and fails `check-jsonschema`. The tag itself is the version source.
- **`UpdateCheckMode: Tags ^v[0-9.]+$`** — the regex is load-bearing, not decoration. `checkupdates` walks
  *this repo's tags*, not the Releases, so every tag is visible to F-Droid's bot whether or not fdroiddata
  mentions it (`check_tags()`: `pattern = mode[5:] if len(mode) > 4 else None`, then
  `re.compile(pattern).match(tag)` against the raw tag name, applied *before* the newest-5 cut). Without the
  filter a `v2.4.0-alpha.0` pre-release tag would be picked up and auto-turned into a `Builds:` entry
  shipping an alpha to every F-Droid user as a stable release. Schema-legal (`^Tags( .*)?$`), and
  `release.yml`'s preflight re-applies the exact same expression to the tag it is building — see
  "Pre-releases" below.

None of this touches the app or the released APK — the moderation model already runs correctly on Google's
litert, so the APK ships unchanged and stays byte-reproducible. This is purely a metadata accommodation. **If
litert is ever bumped, do not move to `2.x`** — it renames the lib and pulls the ai-delivery graph — and
re-verify any TFLite runtime change on-device against `ToxicityInstrumentedTest` (the moderators degrade
silently to allow-all / block-all on a bad interpreter).

## Cutting an off-Play release

`.github/workflows/release.yml` does it: push a `v*` tag and it builds, signs, verifies and drafts the
GitHub Release. Prepare the commit first —

1. Set `knit.versionName` in `gradle.properties`, then `python3 scripts/version-code.py --write`: the versionCode is
   derived from the name (ADR 2026-11.7t9z) and the build refuses a stored one that disagrees. **Keep the tag equal to
   `v<versionName>`** — fdroiddata's `Binaries:` URL expands `%v` to the *versionName*, so a `2.1` /
   `v2.1.0` mismatch breaks the binary lookup. (`AutoUpdateMode` is bare `Version` under `UpdateCheckMode:
   Tags` — see the F-Droid-scanner section below for why `Version v%v` is wrong there.)
2. Update `CurrentVersion` / `CurrentVersionCode` and add a `Builds:` entry in `.fdroid.yml`, and add
   `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt` — F-Droid scrapes `fastlane/metadata/`
   straight from this repo at the built commit (descriptions, screenshots, changelog).
3. Tag `v<versionName>` and push it. The `preflight` job re-checks every one of the above and refuses the
   release if any disagrees, so a mistake costs a re-tag, not a bad artifact.
4. Publish the draft Release, **then** open the fdroiddata MR (see below). Not before: `fdroid build`
   fetches `Binaries:`, which 404s until the Release is public.

The workflow ends at a **draft** Release: the `Binaries:` URL stays 404 until you click publish, which is
the right state while fdroiddata still points at the previous version. Drop `--draft` to go straight out.

### Pre-releases (sideloadable alphas / betas / RCs)

Same workflow, same tag namespace, **same distribution key** — a `v2.4.0-alpha.0` tag produces a signed,
reproducibility-verified APK that testers can sideload. Which path a tag takes is decided by the
versionName alone: a semver pre-release suffix (`-alpha.N` / `-beta.N` / `-rc.N`) means test build,
anything matching `X.Y[.Z]` means stable release.

| | stable `v2.2.3` | pre-release `v2.4.0-alpha.0` |
|---|---|---|
| GitHub Release | **draft**, becomes *Latest* when you publish | **published immediately**, `--prerelease --latest=false` |
| fdroiddata | must name this version | must **not** name it (enforced) |
| Signing key | `knit-dist.jks` | `knit-dist.jks` — same key |
| Reproducibility gate | yes | yes |
| Changelog | `changelogs/<code>.txt` required | optional; falls back to CHANGELOG.md's `## Unreleased` |

Because it carries the distribution certificate, a pre-release **installs in place over an F-Droid, GitHub
or mesh-shared install** and keeps the user's data — which is the whole point, and the reason not to cut
these with a throwaway key. The cost is that a tester cannot go *back*: Android refuses the versionCode
downgrade, so reverting to the shipped stable means uninstalling. The next stable, whose versionCode is
higher again, updates over the alpha normally. The Release notes say all of this.

To cut one:

1. Set `knit.versionName` (e.g. `2.12.0-alpha.0`) and run `python3 scripts/version-code.py --write`. The code
   is `major·10⁷ + minor·10⁵ + patch·10³ + stage·10² + n` (stage alpha 0, beta 1, rc 2, stable 9; ADR
   2026-11.7t9z): 2.12.0-alpha.0 is 21 200 000, its stable 21 200 900. Every hotfix of the shipped line (2.11.x,
   at most 21 199 900) sorts below the next line's pre-releases, so a production patch never pulls Play's alpha
   testers back onto a line that cannot open their database, and nobody has to cut an alpha before a hotfix.
   Each field is at most 99 (major included, which keeps the watch APKs' 1 000 000 000 base clear).
2. **Leave `.fdroid.yml` alone.** No `Builds:` entry, no `CurrentVersion*` bump. Preflight fails the
   release if any of them names the pre-release.
3. Optionally add `fastlane/metadata/android/en-US/changelogs/<code>.txt`; without one the Release notes
   use CHANGELOG.md's `## Unreleased` section.
4. Build `./gradlew :app:assembleRelease` with the bump and the alpha's flags in place, then run
   `python3 scripts/release-smoke.py app/build/outputs/apk/release/app-release-unsigned.apk` on a current emulator
   **and** on an API 29 one (minSdk; any x86_64 `android-29` AVD), then
   `scripts/r8-platform-gate.sh app/build/outputs/mapping/release/mapping.txt` and
   `scripts/dex-api-cast-gate.sh app/build/outputs/apk/release/app-release-unsigned.apk
   app/build/outputs/mapping/release/mapping.txt`. The release skill's CI mirror runs all of them for a stable; an
   alpha has no mirror, and 2.11.0-alpha.1 shipped a build that crashed at its first frame because no minified build
   had been launched since an AGP bump (GitHub #59). The API 29 run is not optional. A class the platform added later
   fails only below that level, so 2.10.x crashed every video send on API 29–30 and would have passed a smoke test on
   a current emulator (ADR 2026-11.zmc6). The smoke test ends by sharing `scripts/fixtures/smoke-video.mp4` into
   Nearby, which is the path that crash was on.
5. Tag `v<versionName>` and push. The Release is published (not drafted) as soon as CI is green.
6. Once the GitHub pre-release is up, play `release:fdroid-repo` on the tag's GitLab pipeline. It puts the
   pre-release into fdroid.getknit.app/repo as Beta ("Our own F-Droid repository" below).

**Before the first pre-release tag ever lands, the `UpdateCheckMode` filter must be merged into
fdroiddata.** Preflight reads `.fdroid.yml`, but `fdroid checkupdates` runs against the merged
`metadata/app.getknit.knit.yml` — our copy is documentation to F-Droid's bot, nothing more. An alpha tagged
while fdroiddata still says a bare `UpdateCheckMode: Tags` is exactly the accident preflight exists to
prevent, and preflight cannot see it. Mirror the line first (it is a one-line MR), confirm it merged, then
tag.

Preflight enforces the separation in **both** directions, because each failure mode is silent otherwise:

- a pre-release tag that `UpdateCheckMode`'s regex would *match* is refused — that is the alpha-ships-to-
  everyone accident;
- a stable tag that the regex would *not* match is also refused — an over-tight regex silently freezes
  F-Droid on the previous version, with no error anywhere.

The `build-fdroid` reproducibility job runs for pre-releases too. It doubles the CI cost of an alpha, and
it is worth it: alphas are exactly where toolchain and dependency churn lands, so a repro break surfaces
while it is cheap to fix rather than at the next stable tag.

### The slim APK (stable Releases only)

A stable tag ships a second APK beside the full one: `knit-X.Y.Z-slim.apk`, built with `-Pslim=true`, for people who
want the radio messenger and nothing else. The preset (`app/build.gradle.kts`) defaults the Internet plane (relays,
link previews), the commons, direct links, both call kinds, speech, Knit Anywhere and translation to OFF; LoRa and peer
updates stay (a slim phone updates from a slim contact only).
Each feature's own `-P` flag still wins, and so does one left in `gradle.properties`: a release tag must carry none of
these keys there, or the slim APK ships the feature (the shipped defaults live in `app/build.gradle.kts`).
Dropping calls drops WebRTC, which is most of the difference: 124.1 MB full against 74.8 MB slim, measured on
2.11.0-alpha.0.

- **Same applicationId, same key, same versionCode.** The two swap in place either way and keep the user's data,
  because every flag it turns off is a visibility switch over data that stays in the database. The versionName gets
  SemVer build metadata, `+slim`, so About, crash reports, a mesh-shared APK's file name and the mapping file
  (`mapping-X.Y.Z-slim.txt.gz`) all say which build it is. Never a hyphen: that is SemVer's pre-release mark, and
  2.13.x's `-slim` made Obtainium read the slim install as another version than its `vX.Y.Z` tag and turn off its
  update detection; build metadata is what it ignores. Release asset names keep the hyphen (`knit-X.Y.Z-slim.apk`),
  so `crash/CrashStore.kt` and `crash-report.yml` spell the map's name with one. Peer updates read the track from the
  suffix (`VersionNames.SLIM_SUFFIX`).
- **f-droid.org never sees it.** `Binaries:` names the full APK, so an F-Droid client following f-droid.org on a slim
  phone offers the full build at the next version. Our own slim repo, fdroid.getknit.app/slim/repo, carries the slim
  APK (below), and the Release notes send slim users there.
- **Same gates as the full APK.** `build-signed` builds it second (with the keystore still present), verifies key,
  ABIs and the VCS stamp, and refuses an APK that still carries `libjingle_peerconnection_so.so`. `build-fdroid` is a
  matrix over preflight's `variants` output, so the slim APK gets its own cold rebuild in F-Droid's image, and
  `publish` runs `apksigcopier compare` on both.
- **Its runtime classpaths are unlocked.** `-Pslim=true` turns calls, speech and translation off, which trips the
  existing `dependencyLocking` carve-out for a release whose runtime differs from the default's. It only removes libraries, and
  `gradle/verification-metadata.xml` still pins the bytes of everything it resolves.
- **Pre-releases ship no slim APK.** `variants` is `["full"]` for them, and the slim build step is skipped.

### Our own F-Droid repository: fdroid.getknit.app

Beside f-droid.org, Knit publishes two F-Droid binary repositories of its own (ADR 2026-12.qu5z):
`https://fdroid.getknit.app/repo` (full: the newest three stable Releases, plus up to three pre-releases above them as
Beta) and `https://fdroid.getknit.app/slim/repo` (the newest three stable slim APKs). They hold the GitHub Releases'
APKs, unchanged, indexed by `fdroid update`. Nothing is rebuilt, so every install updates from any channel.

- **How it is published.** `scripts/fdroid-repo.py`, run by the manual GitLab job `release:fdroid-repo` on skuld,
  rebuilds both indexes from the published Releases on every run and uploads them with `fdroid deploy` (APKs first,
  the index last), then `fdroid-repo/htdocs/.htaccess` to the webroot. Play it after the GitHub Release is public:
  the release skill does for a stable Release, and the pre-release recipe above for an alpha. The script refuses any
  tag but the newest stable or the newest pre-release.
- **The runner is `skuld-protected`** (GitLab runner 12): a project runner on skuld, protected and locked to this
  project, so only protected refs reach the secrets. skuld's shared runner stays unprotected for every other job.
  `v*` tags are protected, created by Maintainers only, and the project keeps protected refs' caches apart.
- **`CurrentVersionCode` is the newest stable Release**, set by the script, never left to fdroidserver, which would
  make the newest APK current, alphas included. Versions above it are Beta, which the F-Droid client offers only with
  unstable updates on.
- **The index key is RSA-4096** (`FDROID_REPO_*` Protected variables, two offline copies) and cannot rotate
  (fdroidserver#1296): a new key means every user re-adds the repo. Its certificate SHA-256 is
  `FDROID_REPO_FINGERPRINT`, and the script refuses a keystore or an index signed by anything else. Neither EC nor a
  post-quantum key will do (ADR 2026-12.qu5z has the emulator results).
- **The upload key** is confined to `~/fdroid.getknit.app` on the server (`rrsync -wo` in `authorized_keys`), a
  DreamHost user of its own, apart from getknit.app's, whose `rsync --delete` deploy never reaches it.
- **`AllowedAPKSigningKeys` comes from `.fdroid.yml`.** The repo adds no fingerprint of its own, so a key rotation
  (ADR 2026-11.spw6) changes it in one place. Step 2's v3.0 rotation also needs the job's `FDROIDSERVER_COMMIT` moved
  to a lineage-aware fdroidserver first.
- **Dry run locally.** Use F-Droid's buildserver image, which has androguard 4.1.4. Debian's 3.4.0a1 fails on Knit's
  `resources.arsc` with `res1 must be zero!`. Use a throwaway keystore in the `FDROID_REPO_*` variables:
  `python3 scripts/fdroid-repo.py --tag <newest tag> --expect-fingerprint <its SHA-256> --work <dir> --dry-run`.

### Keeping `.fdroid.yml` and fdroiddata in sync

`.fdroid.yml` is the source of truth, but it is not copied verbatim — fdroidserver's canonical writer
strips comments, so **comments are the only permitted difference**; every other byte must match the merged
`metadata/app.getknit.knit.yml`. That invariant was silently broken once: the new-app review (MR 43609)
dropped an `AntiFeatures` block, `MaintainerNotes` and every `output:` line, reordered `Categories`
alphabetically, moved `AllowedAPKSigningKeys` after `Builds:`, put builds in ascending versionCode order,
and pruned all but the newest build entry — none of which was mirrored back here until 2.2.3. So work in
this direction: **update the fdroiddata file from `.fdroid.yml`, and reconcile `.fdroid.yml` to whatever
the review actually merges.** Verify with

```bash
diff <(grep -v '^\s*#' .fdroid.yml | grep -v '^$') <(grep -v '^$' ../fdroiddata/metadata/app.getknit.knit.yml)
```

The update MR itself is a two-line-plus-entry change against current `master` (`Update Knit to <version>`,
matching fdroiddata's own convention). `AutoUpdateMode: Version` means F-Droid's bot would eventually pick
the tag up on its own; sending the MR just skips the wait.

**GitHub Actions runs the copy of the workflow that exists at the tag**, so editing `release.yml` only
affects tags cut afterwards. Fixing a workflow bug for an already-created tag means moving the tag.

Required repo secrets (four, repo-level, read only by `build-signed`). The `release` environment, with its
required reviewer and `v*`-tags-only rule, sits on `publish` instead, the one job that publishes anything: the
signed build and the F-Droid rebuild run unattended, and the approval holds only the Release itself. The
review request appears once both builds are done, since a job asks for its deployment only when its `needs`
are met.

| Secret | Value |
|---|---|
| `KNIT_DIST_KEYSTORE_B64` | `base64 -w0 knit-dist.jks` |
| `KNIT_DIST_STORE_PASSWORD` | keystore password |
| `KNIT_DIST_KEY_ALIAS` | `knit-dist` |
| `KNIT_DIST_KEY_PASSWORD` | key password |

They feed `KNIT_SIGNING_*` env vars (`KNIT_UPLOAD_*` still works; the neutral name exists because this
path must never be confused with the Play upload key). The keystore is decoded to `$RUNNER_TEMP`, shredded
in an `if: always()` step, and never enters the workspace or an artifact.

Three things the workflow checks that no local build does:

- **The signing certificate equals `AllowedAPKSigningKeys`.** Signing the public APK with the Play upload
  key is the one unrecoverable mistake here, and it is otherwise invisible until users can't update.
- **The APK is reproducible.** A parallel job rebuilds the same tag *unsigned* inside
  `registry.gitlab.com/fdroid/fdroidserver:buildserver` with no secrets and no Gradle cache, and
  `apksigcopier compare` (the same tool `fdroid verify` uses) proves the signed APK is that build plus a
  signature. A GitHub runner is a third build environment; reproducibility was only ever proven between
  the maintainer's machine and F-Droid's container. Nothing publishes if they diverge.
- **No VCS stamp, all four ABIs.** Cheap regression guards on the two things most likely to silently
  change what gets shipped.

To build one by hand instead: `./gradlew :app:assembleRelease` with `keystore.properties` pointed at
`knit-dist.jks`, then attach the APK under the filename the `Binaries:` URL expects.

Play releases use `knit-upload.jks` (native symbols are on by default for `bundleRelease`); see
`.private/` for the maintainer-only store workflow.

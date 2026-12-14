import com.android.build.api.variant.BuildConfigField
import org.jlleitschuh.gradle.ktlint.reporter.ReporterType
import java.io.ByteArrayOutputStream
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.kover) // test coverage — instruments bytecode + hooks the test run
    alias(libs.plugins.detekt) // static analysis (dev.detekt)
    alias(libs.plugins.ktlint) // Kotlin style/format lint (ktlintCheck / ktlintFormat)
    alias(libs.plugins.androidx.room) // Room 3 schema export (room3 { schemaDirectory(…) } below)
    alias(libs.plugins.compose.screenshot) // Compose Preview Screenshot Testing (src/screenshotTest/, alpha)
}

// Release signing credentials. Loaded from a gitignored keystore.properties at the repo root, falling back
// to env vars (CI). Absent creds → the release build is left unsigned (see android.signingConfigs), so
// assembleRelease still runs without secrets — which is also exactly what F-Droid's buildserver produces.
// Never commit a key.
//
// This config is credential-GENERIC and serves two distinct signing identities: the Play *upload* key for
// `bundleRelease`, and the public distribution key for the `assembleRelease` APK that F-Droid verifies and
// redistributes. You pick one by which keystore the credentials point at; the build never sees both. See
// keystore.properties.example and .agents/context/distribution.md.
val keystoreProps =
    Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }

// Env fallback accepts KNIT_SIGNING_* (identity-neutral, preferred) before the original KNIT_UPLOAD_*
// names. Both still work; the rename exists because "UPLOAD" is actively misleading for the identity that
// matters most — .github/workflows/release.yml feeds this the *distribution* key, whose certificate is
// pinned forever in fdroiddata. Signing the public APK with the Play upload key by mistake is the one
// unrecoverable error here, so the variable shouldn't be named after the wrong key.
fun releaseSigningCred(
    prop: String,
    envSuffix: String,
): String? =
    (
        keystoreProps.getProperty(prop)
            ?: System.getenv("KNIT_SIGNING_$envSuffix")
            ?: System.getenv("KNIT_UPLOAD_$envSuffix")
    )?.takeIf { it.isNotBlank() }

// Native-symbol extraction: ON by default for the **AAB** (Play) path, OFF for the **APK** (F-Droid) path.
//
// It is the one part of the release build that depends on a tool outside the Gradle/AGP pin — the NDK's
// llvm-objcopy/llvm-strip — and AGP degrades SILENTLY when the NDK is absent (it warns and ships the
// prebuilt .so unstripped). That makes the output bytes a function of the *build machine*, which breaks
// the F-Droid reproducible-build contract: F-Droid rebuilds this commit on their buildserver — which has
// no NDK, and no `ndk:` line in .fdroid.yml — and byte-compares against the APK we publish, so "stripped
// here, unstripped there" is a verification failure.
//
// Hence the split rather than a global default. Symbols ride in the AAB's BUNDLE-METADATA and never enter
// an APK, so turning them on for `bundle*` costs the APK nothing, while `assembleRelease` stays NDK-free
// and byte-identical on every machine (see packaging.jniLibs below). Keying off the requested task is what
// makes that automatic: the Play AAB is cut by hand, and 2.2.2/vc11 shipped to open testing with **zero**
// debug symbols because the flag was forgotten — the silent-degradation failure mode, one level up.
//
// `-Pknit.nativeSymbols=<bool>` still overrides in either direction: force it off for a bundle on a
// machine with no NDK, or on for an APK build (don't — it un-pins the APK from the no-strip path).
// startParameter is part of the configuration-cache key, so this re-resolves when the task list changes.
val bundleRequested = gradle.startParameter.taskNames.any { it.contains("bundle", ignoreCase = true) }
val nativeSymbols = (project.findProperty("knit.nativeSymbols") as? String)?.toBoolean() ?: bundleRequested

// The slim APK: `-Pslim=true` is a preset for the core radio messenger, which every stable GitHub Release ships beside
// the full APK (`knit-X.Y.Z-slim.apk`, .github/workflows/release.yml). It defaults the Internet plane (relays, link
// previews), the commons, direct links, both call kinds, speech, Knit Anywhere, translation and face redaction to OFF, and tags the
// versionName with SemVer build metadata, `+slim` (`-slim` through 2.13.x), so About, crash reports and a shared APK name it. Each feature's own flag still wins, so a flag
// left in gradle.properties beats the preset: the shipped defaults live here, never there. Same applicationId and key as the full build, so the
// two install over each other and keep the user's data. Absent, it changes nothing: F-Droid's -P-free rebuild stays
// identical. See .agents/context/distribution.md.
val slim = (project.findProperty("slim") as? String)?.toBoolean() == true

// versionCode is derived from versionName (ADR 2026-11.7t9z): major·10⁷ + minor·10⁵ + patch·10³ + stage·10² + n, stage
// alpha 0, beta 1, rc 2, stable 9. Every hotfix of a line sorts below every pre-release of the next, so a production
// patch never pulls Play's alpha testers back onto a line that cannot open their database, and a stable outranks its own
// pre-releases. gradle.properties still stores `knit.versionCode` (fdroiddata's UpdateCheckData reads it from that file,
// and :wear / :watchface add it to their base), so the build refuses a stored value that disagrees rather than pick
// one. scripts/version-code.py is the same formula for release.yml's preflight; its tests pin this one's weights.
val knitVersionName: String = providers.gradleProperty("knit.versionName").get()
val knitVersionCode: Int =
    run {
        val stages = mapOf("alpha" to 0, "beta" to 1, "rc" to 2)
        val stableStage = 9
        val m =
            Regex("""(\d+)\.(\d+)\.(\d+)(?:-(alpha|beta|rc)\.(\d+))?""").matchEntire(knitVersionName)
                ?: throw GradleException("knit.versionName '$knitVersionName' is not X.Y.Z or X.Y.Z-(alpha|beta|rc).N")
        val (major, minor, patch) = (1..3).map { m.groupValues[it].toInt() }
        val stage = stages[m.groupValues[4]] ?: stableStage
        val n = m.groupValues[5].toIntOrNull() ?: 0
        // Major stops at 99 so a phone code stays below the watch APKs' 1 000 000 000 base.
        if (major > 99 || minor > 99 || patch > 99 || n > 99) {
            throw GradleException("knit.versionName '$knitVersionName' is out of range: each field at most 99")
        }
        major * 10_000_000 + minor * 100_000 + patch * 1_000 + stage * 100 + n
    }.also { derived ->
        val stored = providers.gradleProperty("knit.versionCode").get()
        if (stored != derived.toString()) {
            throw GradleException(
                "knit.versionCode=$stored but $knitVersionName derives $derived (ADR 2026-11.7t9z): " +
                    "run scripts/version-code.py --write",
            )
        }
    }
val offWhenSlim: Boolean? = if (slim) false else null

// Internet (spool) relay plane — the whole feature's visibility switch, read here because both
// defaultConfig and buildTypes.release need it. Null means "no opinion", which resolves to ON
// everywhere as of 2.4.0 (ADR 064 — the feature is introduced, so the switch it hid is now the user's
// own, not the build's); `-PinternetPlane=true|false` overrides either way. See the BuildConfig fields
// below for what the flag actually gates, and note that ON here means *visible and reachable*, never
// *enabled*: `SettingsStore.spoolEnabled` still defaults false behind a consent sheet.
val internetPlane = (project.findProperty("internetPlane") as? String)?.toBoolean() ?: offWhenSlim

// LoRa (Meshtastic-over-BLE) plane — the same kind of visibility switch, now ON everywhere as of 2.5.0
// (ADR 2026-09.6gtm), overridable with `-PloraPlane=true|false`. It gates the LoRa child in the composite
// transport, the settings screen + its route, and SettingsStore.loraEnabled. Not a code strip (R8 prunes
// the `if (LORA_PLANE)` branches); the default lives in source so F-Droid's -P-free rebuild stays identical.
// ON means *visible and reachable*, never *enabled*: `SettingsStore.loraEnabled` still defaults false, and
// a board has to be paired and set up before a single frame leaves over the radio.
val loraPlane = (project.findProperty("loraPlane") as? String)?.toBoolean()

// The MeshCore board plane (ADR 2026-11.gsqu): a second LoRa plane instance over the same core, one per board kind. ON in
// every build since the 2026-11-22 amendment (it was debug-only until then), overridable with
// `-PmeshcorePlane=true|false`, and never on without the LoRa plane. Read once, as `di/BUILT_BOARD_KINDS`, where Stage 5 adds the MeshCore child; until then it
// builds nothing. Not a code strip, and the defaults live in source so F-Droid's -P-free rebuild stays identical.
val meshcorePlane = (project.findProperty("meshcorePlane") as? String)?.toBoolean()

// The commons (a private relay's group chat, ADR 2026-09.wx8e, spec §7.4) — the same kind of visibility
// switch: introduced at 2.11.0, so ON in every build (the ADR's 2026-11-08 amendment) and OFF in the slim APK,
// overridable with `-Pcommons=true|false`. It gates the store the mesh and the relay editor are handed
// (`CommonsStore` stays null, so no room is ever subscribed, posted to or listed), the relay row's Join / Leave
// line, and the room's notification channel. Not a code strip (R8 prunes the `if (COMMONS)` branches), and the
// defaults live in source so F-Droid's -P-free rebuild stays identical.
val commons = (project.findProperty("commons") as? String)?.toBoolean() ?: offWhenSlim

// The developer view (ADR 2026-10.s7wg): the message inspector at the foot of Message details and the mesh HUD over
// every screen, both behind a Diagnostics switch that is off by default. ON in debug, OFF in a shipped artifact,
// overridable with `-PdevView=true|false` (a testers' alpha may carry it). Read once, as `DEV_VIEW_WIRED` in `di/`;
// its Koin definitions and the switch row sit behind it, so R8 drops the view from a build without it. The defaults
// live in source so F-Droid's -P-free rebuild stays identical.
val devView = (project.findProperty("devView") as? String)?.toBoolean()

// The public relay directory (`hosted.getknit.app/api/v1/public-spools`, ADR 2026-10.8kfx): whether a phone with the
// Internet plane on reads it once a day. OFF in every build until the coordinator says the endpoint is live; until then
// a phone picks its home from the copy it ships (`PublicSpools.BAKED`). `-PspoolDirectory=true` turns it on.
val spoolDirectory = (project.findProperty("spoolDirectory") as? String)?.toBoolean()

// The BLE side channel (small floodable frames on non-connectable extended-advertising pages, knit/knit-next#13)
// — the same kind of visibility switch: ON in debug and in a shipped artifact,
// overridable with `-PbleSidePlane=true|false`. It gates the one seam, the `BleSideChannel` the DI hands
// `BluetoothMeshTransport` (null while dark: no page is ever aired or listened for, and the presence advert
// carries no flag). Not a code strip (R8 prunes the `if (BLE_SIDE_PLANE)` branch), and the defaults live in
// source so F-Droid's -P-free rebuild stays identical.
val bleSidePlane = (project.findProperty("bleSidePlane") as? String)?.toBoolean()

// Finding an iPhone through its GATT payload (companion change A3, knit-next#101): a foreground iPhone advertises
// only the 0xFE30 UUID, so the presence scan also matches that UUID, reads the peer's payload characteristic, and
// the advert sets FLAG_DIALS_GATT_PEERS so a lower-id iPhone waits to be dialed. ON in debug and in a shipped
// artifact, overridable with `-PbleGattPeers=true|false`. It gates the reader, the second scan filter and the flag
// together — a flag without a reader strands the pair. Not a code strip, and the defaults live in source so
// F-Droid's -P-free rebuild stays identical.
val bleGattPeers = (project.findProperty("bleGattPeers") as? String)?.toBoolean()

// Asking neighbours which of them holds a blob before asking one for it (`blobhave`/`blobhas`, ADR 2026-10.6e5t):
// ON in debug and in a shipped artifact, overridable with `-PblobQuery=true|false`. It gates the asking only — every
// build advertises CAP_BLOB_HAVE and answers a query, so a mixed fleet works.
// Off, every neighbour gets ADR 2026-10.f7gg's blind round. Not a code strip, and the defaults live in source so
// F-Droid's -P-free rebuild stays identical.
val blobQuery = (project.findProperty("blobQuery") as? String)?.toBoolean()

// The BLE Coded PHY experiment (long range, getknit/knit#29, ADR 2026-10.yvn6): a second presence set on the Coded
// PHY, an all-PHY presence scan, and per-link steps between 1M and Coded S=8 — ON in debug and in a shipped
// artifact, overridable with `-PbleCodedPhy=true|false`. It gates the one seam, the mode flow the DI hands
// `BluetoothMeshTransport` (OFF while dark: no Coded set, the legacy scan, no PHY handle), and the Diagnostics row
// and `…debug.PHY` that set the mode. Not a code strip, and the defaults live in source so F-Droid's -P-free rebuild
// stays identical.
val bleCodedPhy = (project.findProperty("bleCodedPhy") as? String)?.toBoolean()

// The Bluetooth link boost (knit-next#120): a link feeding a file asks for CONNECTION_PRIORITY_HIGH through a GATT
// client on its own ACL, and the 1M/2M file budget rises while every feeding link reports the short interval — ON in
// debug and in a shipped artifact, overridable with `-PbleLinkBoost=true|false`. Off, no link opens a client for it
// and every feed keeps the base budget. Not a code strip, and the defaults live in source so F-Droid's -P-free rebuild
// stays identical.
val bleLinkBoost = (project.findProperty("bleLinkBoost") as? String)?.toBoolean()

// The Bluetooth feed window (ADR 2026-10.nsr7's phase 2): a file to an Android peer that reports its progress is
// clocked by those reports, keeping about half a second queued ahead of the receiver, instead of the fixed pace
// budgets — ON in debug and in a shipped artifact, overridable with `-PbleFeedWindow=true|false`, and switchable at
// run time on a debug build (`…debug.LINKTUNE --es feed window|pace`). Not a code strip, and the defaults live in
// source so F-Droid's -P-free rebuild stays identical.
val bleFeedWindow = (project.findProperty("bleFeedWindow") as? String)?.toBoolean()

// The Wear OS status service (ADR 2026-09.wetm: an RFCOMM socket, and a read-only GATT characteristic behind it, that a
// bonded watch reads the mesh state from; the watch app is the opt-in `:wear` module) — ON in debug and in a shipped
// artifact since the ADR's eighth amendment, overridable with `-PwearStatus=true|false`. It gates the one seam, the
// `WearStatusServer` definition in the DI graph (absent while dark, so `MeshService` opens no server); the store's fold
// and the Settings row read the flag too and only follow it (dark, the switch reads off and the row is hidden). Lit, the
// server still opens nothing until the person turns Settings › Watch on. Not a code strip (R8
// prunes the `if (WEAR_STATUS)` branch), and the defaults live in source so F-Droid's -P-free rebuild stays identical.
val wearStatus = (project.findProperty("wearStatus") as? String)?.toBoolean()

// The Wear OS status service's LE fallback (ADR 2026-09.wetm's eighth amendment): the GATT characteristic behind the
// RFCOMM socket, and the connectable advert it raises while the mesh is paused. ON in debug, so the lab can learn which
// transport other watches' bonds carry; OFF in a shipped artifact, which serves RFCOMM alone: a connectable advert lets
// anyone in range connect, list the GATT table and see a Knit phone with Watch on, during the pause a person asked to be
// quiet. Overridable with `-PwearStatusLe=true|false`, which `:wear` reads too, so a watch and a phone built with one
// value agree on the routes. Its one seam is the `leFallback` argument the DI hands `WearStatusServer`. The defaults
// live in source so F-Droid's -P-free rebuild stays identical.
val wearStatusLe = (project.findProperty("wearStatusLe") as? String)?.toBoolean()

// Peer updates (ADR 2026-11.29m7): an older Knit asks a nearby contact for the newer one, which crosses over a direct
// transfer and installs over this one. ON in debug and in a shipped APK, the slim one included (the slim preset leaves
// it alone: a slim phone updates from a slim contact, `UpdateEligibility`'s track), overridable with
// `-PpeerUpdate=true|false`, and never in an App Bundle: Play forbids an app updating itself outside Play, so a bundle
// build carries neither the flag nor the install permission (`src/peerUpdate/AndroidManifest.xml`), and a release APK
// built in the same invocation as a `bundle*` task would lose it too (release.yml refuses one without the permission).
// The defaults live in source so F-Droid's -P-free rebuild stays identical.
val peerUpdate = (project.findProperty("peerUpdate") as? String)?.toBoolean()
val peerUpdateBuilt = !bundleRequested && (peerUpdate ?: true)

// Direct Internet links between contacts (ADR 2026-10.a5yj): an on-demand UDP link to one contact, the rendezvous cast
// through a spool. Introduced at 2.11.0: ON in every build (the ADR's 2026-11-08 amendment) and OFF in the slim APK,
// overridable with `-PdirectLinks=true|false`. Read once, as `DIRECT_LINKS_WIRED` in `di/`; off, nothing of the link is
// wired, no capability bit is advertised and no `link` signal is sent or answered. The person's own switch
// (`SettingsStore.directLinksEnabled`) still defaults off. Not a code strip (R8 prunes the branches), and the defaults
// live in source so F-Droid's -P-free rebuild stays identical.
val directLinks = (project.findProperty("directLinks") as? String)?.toBoolean() ?: offWhenSlim

// The blinded advert (ADR 2026-11.xp6d's staging, knit-next #285) — two flags, each overridable on its own. Off, a phone
// still reads tags, advertises `CAP_BLIND_ADVERT`, and receives, stores and resolves its contacts' presence keys.
//  - `presenceKeys`: minting and sending this phone's own presence keys to its linked direct contacts. ON in every build,
//    so contacts hold each other's keys before any of them airs a tag; `-PpresenceKeys=true|false`.
//  - `blindAdvert`: writing tags (the advert airs a rotating tag in place of the node id). ON in every build since
//    release N+1 (2.12.0 was release N; the ADR's 2026-11-22 amendment); `-PblindAdvert=true|false`.
// Read once each, in `di/`. Not a code strip, and the defaults live in source so F-Droid's -P-free rebuild stays identical.
// Post-quantum DM roots and identities (ADR 2026-11.d97g, the pqxdh contract §2): the switch's default, set per build
// type (contract revision 43). ON in debug since the interop run with knit-ios passed (the flip); OFF in release, and so
// in staging and nonMinifiedRelease, until a later order turns it on there. The code ships in every build, nothing is
// stripped. `-PpostQuantum=true|false` overrides both, and a debug build's bridge can override it at run time
// (`RATCHET --es pq`); a release build has no run-time switch. Once an identity has published its `pqkeys` or pinned a
// peer's, nothing turns it off, so a release over an identity a debug build published stays on. Read once, in `di/`;
// the defaults live in source so F-Droid's -P-free rebuild stays identical.
val postQuantum = (project.findProperty("postQuantum") as? String)?.toBoolean()
val presenceKeys = (project.findProperty("presenceKeys") as? String)?.toBoolean()
val blindAdvert = (project.findProperty("blindAdvert") as? String)?.toBoolean()

// Voice calls (docs/VOICE_CALLS.md), speech and Knit Anywhere — four flags, each overridable on its own (ADR
// 2026-10.swvp). Live calls, mesh calls and Knit Anywhere are introduced: ON in every build since 2.10.0-beta.0 (the
// ADR's 2026-10-22 amendment), and speech since 2.11.0 (its 2026-11-08 amendment). The slim APK turns all four off.
//  - `-PliveCalls=true|false`: live calls over WebRTC (ADR 2026-10.3tee). The only one that packages libwebrtc, ~48 MB
//    of native code across the four ABIs, with `src/liveCalls/keepRules`.
//  - `-PmeshCalls=true|false`: the walkie-talkie over the mesh (§3.11, ADR 2026-10.79yb). Its Opus is the platform's
//    MediaCodec, so a build with it and without live calls packages no WebRTC at all.
//  - `-Pstt=true|false`: walkie transcripts, live captions and voice-note transcripts (ADR 2026-10.nz3g, 2026-10.am8d).
//    It is off wherever both call kinds are; on, it packages Moonshine and `src/stt/` (the model's download service, its
//    keep rule).
//  - `-PknitAnywhere=true|false`: getting and keeping Knit Anywhere tickets, free tickets and the supporter badge
//    (ADR 2026-10.s3ep, 2026-10.r99s). No library of its own, so it decides only what is wired.
// `-Pcalls=true|false` sets both call kinds at once (each kind's own flag still wins). Either kind brings core-telecom
// (every call is a self-managed Telecom call, ADR 2026-10.wbua) and `src/calls/AndroidManifest.xml` (the call screen,
// its service, receiver and permissions). Main compiles in every variant against `compileOnly` WebRTC, core-telecom and
// Moonshine; off, `di/CallWiring` builds none of a feature's graph and R8 drops the classes only that graph reached. The
// debug build packages all three libraries whatever the flags say (it is locked); a release-shaped build with
// libraries other than the default's (WebRTC, core-telecom and Moonshine) is a maintainer's or the slim APK, so its
// runtime classpaths go unlocked (`dependencyLocking` below). The defaults live in source so F-Droid's -P-free rebuild
// stays identical.
val calls = (project.findProperty("calls") as? String)?.toBoolean() ?: offWhenSlim
val liveCalls = (project.findProperty("liveCalls") as? String)?.toBoolean() ?: calls
val meshCalls = (project.findProperty("meshCalls") as? String)?.toBoolean() ?: calls
val stt = (project.findProperty("stt") as? String)?.toBoolean() ?: offWhenSlim
val knitAnywhere = (project.findProperty("knitAnywhere") as? String)?.toBoolean() ?: offWhenSlim
val liveCallsInDebug = liveCalls ?: true
val liveCallsInRelease = liveCalls ?: true
val meshCallsInDebug = meshCalls ?: true
val meshCallsInRelease = meshCalls ?: true
val callsInDebug = liveCallsInDebug || meshCallsInDebug
val callsInRelease = liveCallsInRelease || meshCallsInRelease
// Group mesh calls (ADR 2026-11.ry36, docs/VOICE_CALLS.md §3.15): the group walkie, a group's walkie channel on the
// walkie's own wiring. ON in every build since 2.14.0-alpha.0 (the ADR's 2026-12-01 amendment; debug-only before),
// overridable with `-PgroupMeshCalls=true|false`, and never on without mesh calls, so the slim APK leaves it out with
// them. No library of its own, so it decides only what is wired; the defaults live in source so F-Droid's -P-free
// rebuild stays identical.
val groupMeshCalls = (project.findProperty("groupMeshCalls") as? String)?.toBoolean()
val groupMeshCallsInDebug = (groupMeshCalls ?: true) && meshCallsInDebug
val groupMeshCallsInRelease = (groupMeshCalls ?: true) && meshCallsInRelease
// A group mesh call's audio over a Wi-Fi Direct group one member hosts, with Bluetooth bridges for the members off it
// (ADR 2026-12.fc65). ON in every build since 2.14.0-alpha.0 (the ADR's 2026-12-03 amendment; debug-only before),
// overridable with `-PgroupLane=true|false`, and never on without group mesh calls. No library of its own; the defaults
// live in source for F-Droid's -P-free rebuild.
val groupLane = (project.findProperty("groupLane") as? String)?.toBoolean()
val groupLaneInDebug = (groupLane ?: true) && groupMeshCallsInDebug
val groupLaneInRelease = (groupLane ?: true) && groupMeshCallsInRelease
// Editing a sent message (ADR 2026-12.awwd): the Edit action in a DM or group. Introduced at 2.15.0, so ON in every
// build, the slim APK included, overridable with `-PmessageEdits=true|false`. Receiving an edit is never gated. No
// library; the defaults live in source for F-Droid's -P-free rebuild.
val messageEdits = (project.findProperty("messageEdits") as? String)?.toBoolean()
val messageEditsInDebug = messageEdits ?: true
val messageEditsInRelease = messageEdits ?: true
// Sending several photos at once as one album (ADR 2026-12.tpnz): the picker's multiple selection and the staged album.
// Introduced at 2.15.0, so ON in every build, the slim APK included, overridable with `-PphotoAlbums=true|false`.
// Receiving an album, and drawing it as a grid, is never gated. No library; the defaults live in source for F-Droid's
// -P-free rebuild.
val photoAlbums = (project.findProperty("photoAlbums") as? String)?.toBoolean()
val photoAlbumsInDebug = photoAlbums ?: true
val photoAlbumsInRelease = photoAlbums ?: true
// Editing a staged photo before it is sent (GitHub #25): marker, emoji, text, opaque boxes, crop and turn, with undo,
// over the staged photo's own bytes. Introduced at 2.15.0, so ON in every build, the slim APK included, overridable
// with `-PimageEditor=true|false`. Nothing is received differently: an edit is sent as any photo is. No library; the defaults
// live in source for F-Droid's -P-free rebuild.
val imageEditor = (project.findProperty("imageEditor") as? String)?.toBoolean()
val imageEditorInDebug = imageEditor ?: true
val imageEditorInRelease = imageEditor ?: true
// A hardware push-to-talk button (GitHub #71): a paired BLE button's hold talks in a walkie session, else records a
// voice note to one pinned conversation, from a microphone foreground service the user arms. ON in debug, OFF in release
// until its device trial and security review pass, overridable with `-PpttButton=true|false`. Off, `src/ptt/` (the
// service and its microphone permission) is not merged and `di/PttWiring` builds nothing. Nothing on the wire changes.
val pttButton = (project.findProperty("pttButton") as? String)?.toBoolean()
val pttButtonInDebug = pttButton ?: true
val pttButtonInRelease = pttButton ?: false
// A group mesh call's frames cast through a spool into the group's own scope, for the members no radio reaches (ADR
// 2026-12.f92p). ON in every build since 2.14.0-alpha.1 (the ADR's 2026-12-04 amendment; debug-only before),
// overridable with `-PgroupCasts=true|false`, and never on without group mesh calls. No library of its own; the defaults
// live in source for F-Droid's -P-free rebuild.
val groupCasts = (project.findProperty("groupCasts") as? String)?.toBoolean()
val groupCastsInDebug = (groupCasts ?: true) && groupMeshCallsInDebug
val groupCastsInRelease = (groupCasts ?: true) && groupMeshCallsInRelease
val sttInDebug = (stt ?: true) && callsInDebug
val sttInRelease = (stt ?: true) && callsInRelease
// Offline message translation (ADR 2026-10.t2h6): introduced at 2.11.0, so ON in every build type (the ADR's 2026-11-08
// amendment) and OFF in the slim APK, overridable with `-Ptranslate=true|false`. On, it packages the `translate-native`
// AAR (gradle/libs.versions.toml). Nothing is downloaded until the reader first asks for a translation.
val translate = (project.findProperty("translate") as? String)?.toBoolean() ?: (offWhenSlim ?: true)

// Covering faces in a photo being sent (ADR 2026-10.whkk): introduced at 2.13.0, so ON in every build type (the ADR's
// 2026-11-19 amendment) and OFF in the slim APK, overridable with `-PfaceRedaction=true|false`. On, it packages
// `src/faceRedaction/assets` (the YuNet model, ~240 KB, checked by `checkModerationModels`) and wires the detector, the
// review screen and the Settings › Chats row; off, `di/FaceRedactionWiring` builds none of them, the switch is hidden
// whatever the store holds, and R8 drops the classes only that graph reached. No library of its own (it runs on the
// LiteRT the classifiers already package), so no lock state moves. The defaults live in source so F-Droid's -P-free
// rebuild stays identical.
val faceRedaction = (project.findProperty("faceRedaction") as? String)?.toBoolean() ?: (offWhenSlim ?: true)
val faceRedactionInDebug = faceRedaction
val faceRedactionInRelease = faceRedaction

// Sticker packs from other apps (ADR 2026-12.xhy9, docs/STICKER_PACKS.md): another app offers Knit a pack through
// `ADD_STICKER_PACK`, and the person adds it or not. Introduced at 2.15.0, so ON in every build, the slim APK included,
// overridable with `-PstickerPacks=true|false`. On, it adds the exported import activity
// (`src/stickerPacks/AndroidManifest.xml`), so off the action resolves to nothing and no app can reach the door; and it
// is read once, as `STICKER_PACKS_WIRED` in `di/`, which wires the import, the tray's pack tabs and Settings › Chats ›
// Sticker packs. The tables (DB v44) are in every build: the schema never depends on a flag. No library of its own, so no
// lock state moves; not a code strip, and the defaults live in source so F-Droid's -P-free rebuild stays identical.
val stickerPacks = (project.findProperty("stickerPacks") as? String)?.toBoolean()
val stickerPacksInDebug = stickerPacks ?: true
val stickerPacksInRelease = stickerPacks ?: true

// ABIs packaged into the **debug** APK. Debug is unminified and carries both tflite models, so it is
// ~150 MB before native libs; the four-ABI default adds ~28 MB more, of which the two 32-bit slices are
// dead weight — every lab Pixel is arm64-v8a and every Gradle-managed emulator image is x86_64, so
// nothing we install on locally runs x86 or armeabi-v7a (the FTL runner adds armeabi-v7a back for its
// 32-bit API-29 device). Dropping them saves ~12 MB per install, which is real
// time on a lab device whose adb link is slow (a phone associated to 2.4 GHz pushes ~0.5 MB/s, vs
// ~40 MB/s on 5 GHz — that ratio is what makes debug APK size worth caring about at all).
//
// **x86_64 must stay**: `pixel7api33`/`pixel8api34` are x86_64 system images, and SQLCipher is loaded via
// System.loadLibrary at DB open, so stripping it fails every instrumented test at the first Room access.
// `-Pknit.debugAbis=arm64-v8a` narrows further for a device-only reflash (another ~8 MB); pass an empty
// value to package every ABI, as an unfiltered build would.
//
// Scoped to the debug build type on purpose. This is a *packaging filter*, not the NDK toolchain
// (`abiFilters` needs no NDK installed, unlike `ndk { debugSymbolLevel }`), but release-APK bytes are
// byte-compared by F-Droid — so release and staging keep every ABI and are untouched by this.
// See `.agents/context/distribution.md`.
// Maintainer-only: adds the release-shaped, UNMINIFIED variant the baseline-profile generator runs
// against. Off unless asked for, so an ordinary build resolves exactly the configurations
// app/gradle.lockfile records and F-Droid's rebuild sees a build script with three build types, as it
// always has. Profiles have to be collected unminified because the rules name classes and methods in
// source form — R8 rewrites them into the shipped profile itself (`minifyReleaseWithR8` emits its own
// art profile), so collecting from an already-obfuscated build would map names twice and yield nothing.
// See .agents/context/baseline-profile.md.
val baselineProfileGen = (project.findProperty("knit.baselineProfile") as? String)?.toBoolean() == true

val debugAbis =
    ((project.findProperty("knit.debugAbis") as? String) ?: "arm64-v8a,x86_64")
        .split(",")
        .map { it.trim() }
        .filter { it.isNotEmpty() }

// The mesh-lab classes not board-ready yet. A boards run (`-Pknit.labBoards=true`, MeshLab.BOARDS_ENV) leaves them out,
// in the CI jobs and in the chaos shards alike. Each fails every boards run and passes every plain one (2026-10-29),
// because it assumes no LoRa or hides a real interaction still to be told apart. Take a class off the list once it passes.
val labClassesNotBoardReady =
    listOf(
        "CustodyQuotaLabTest",
        "LargeAttachmentLabTest",
        "LoraPocketLabTest",
        "PullBudgetLabTest",
        "RoomFloodLabTest",
        "StrandedAttachmentLabTest",
        "StrangerBacklogLabTest",
    )

// Unit-test JVMs side by side (#346): one fork ran the ~10,400 tests in about 13 minutes on the 24-core workstation.
// Locally a fork per 6 cores, at most 4 (~2.5 GB each: testDebugUnitTest's heap plus Robolectric's Metaspace); CI keeps
// one, its runners being one to four vCPUs, unless the job passes `-Pknit.testForks=<n>`. testDebugUnitTest takes this
// many forks and `unitTests` (below) this many shards of one fork each. `org.gradle.workers.max` still caps it, and
// scripts/gradle-turn.sh budgets the memory beside other builds.
val unitTestForks =
    providers
        .gradleProperty("knit.testForks")
        .map(String::toInt)
        .orElse(
            providers.environmentVariable("CI").map { 1 }.orElse(
                (Runtime.getRuntime().availableProcessors() / 6).coerceIn(1, 4),
            ),
        ).get()
        .coerceAtLeast(1)

android {
    namespace = "app.getknit.knit"
    // Turns on the `screenshotTest` source set for the Compose Preview Screenshot Testing plugin (the
    // gradle.properties flag of the same name is the other half). See .agents/context/testing.md.
    experimentalProperties["android.experimental.enableScreenshotTest"] = true
    // API 37.1. Bumped off 36.1 to clear the `minCompileSdk=37` gate that androidx started shipping
    // (core-ktx 1.19.0, lifecycle 2.11.0, Compose UI 1.12.0, okhttp-android 5.5.0 all declare it), which
    // any 37.x satisfies. compileSdk only sets which APIs are *visible* to the compiler — runtime behavior
    // is `targetSdk`, deliberately left at 36, so this carries no behavior-change or Play-policy
    // consequence. Lint's NewApi still guards every call against minSdk 29.
    //
    // DO NOT bump the minor (or buildToolsVersion below) without checking F-Droid first. Their buildserver
    // installs SDK packages through f-droid/android-sdk-transparency-log, and a package Google publishes
    // but that log does not carry does not exist there — a release blocker, not a warning. 37.1 shipped
    // that way in 2026-08 (`Failed to find package 'platforms;android-37.1'`; 6407e7d reverted it, and
    // the release workflow's reproducibility job is what caught it) and came back on 2026-09-15 once the
    // image resolved it. Test in the image itself, not the log's JSON, which the image lags:
    //   docker run --rm registry.gitlab.com/fdroid/fdroidserver:buildserver \
    //     sdkmanager --install "platforms;android-37.1" "build-tools;37.0.0"
    // then mirror the bump into .gitlab-ci.yml, qodana.yaml and .github/workflows/release.yml.
    // See .agents/context/distribution.md.
    compileSdk {
        version =
            release(37) {
                minorApiLevel = 1
            }
    }
    // Build-tools 37.0.0, above AGP 9.5.0's 36.0.0 default. AGP takes aapt2, d8/r8 and apksig from Maven,
    // so this revision decides no packaged byte (verified: the unsigned release APK is identical under
    // 36.0.0 and 37.0.0); it is pinned so every builder — both CIs, Qodana and F-Droid's image — installs
    // the one package the build will use instead of whatever AGP would auto-download.
    buildToolsVersion = "37.0.0"

    // Pinned ONLY to run llvm-objcopy for release native-symbol extraction (see debugSymbolLevel in
    // buildTypes) — this app compiles no native code, so the exact version is not correctness-sensitive;
    // any recent NDK extracts the same .dynsym. It's pinned for reproducibility and because a missing NDK
    // fails SILENTLY (empty symbols, no build error). BUMP POLICY: only in lockstep with an AGP upgrade,
    // to AGP's new *default* NDK (AGP release notes → "Default NDK version"; a stale/missing pin also shows
    // up as an `android.ndkVersion …` build warning). Don't chase NDK releases on their own cadence — with
    // no native build there's nothing to gain. After bumping: `sdkmanager "ndk;<ver>"` on every build
    // machine + CI, then re-verify the .sym files land in the AAB's BUNDLE-METADATA (the failure is silent).
    // Set ONLY on the AAB path (any `bundle*` task, or -Pknit.nativeSymbols=true) so an APK build needs no
    // NDK at all — see the nativeSymbols comment above the android block.
    if (nativeSymbols) ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "app.getknit.knit"
        // minSdk 29 is the shared data-path floor: BLE L2CAP CoC and the Wi-Fi Aware NDP
        // (WifiAwareNetworkSpecifier.Builder) are both API 29. Both radios run on 29+. Wi-Fi Aware uses
        // Instant Communication Mode + NEARBY_WIFI_DEVICES on 33+ and ACCESS_FINE_LOCATION (no ICM) on 29-32;
        // BLE uses the split BLUETOOTH_* perms on 31+ and legacy BLUETOOTH/BLUETOOTH_ADMIN on 29-30. Location
        // is confined to 29-32 (maxSdkVersion 32); 33+ stays location-free.
        minSdk = 29
        targetSdk = 36
        // knit.versionName in gradle.properties is the source of truth; the code is derived from it (see
        // knitVersionCode above, ADR 2026-11.7t9z).
        versionCode = knitVersionCode
        versionName = knitVersionName
        if (slim) versionNameSuffix = "+slim"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Android Test Orchestrator isolation: wipe app data (identity keystore + SQLCipher DB + DataStore)
        // between instrumentation tests so each test re-generates a fresh identity and re-seeds a clean demo
        // DB. Paired with testOptions.execution below; on Firebase Test Lab pass the same via
        // `--use-orchestrator --environment-variables clearPackageData=true` (see .agents/context/testing.md).
        testInstrumentationRunnerArguments["clearPackageData"] = "true"
        // TestStorage output (the a11y reports, test screenshots): AGP creates the test-services output
        // directory before the run and pulls it into additional_test_output after. Without it every
        // TestStorage.openOutputFile fails locally with "No parent directory"; FTL provides its own.
        testInstrumentationRunnerArguments["useTestStorageService"] = "true"

        // Demo-screenshot mode: when built with `-PseedDemo=true`, the app seeds a realistic data set
        // and swaps in a no-op transport so every screen renders populated on an emulator (no real
        // mesh). Defaults false, so release/normal builds are unaffected. See DemoSeeder/DemoTransport.
        // Demo-trailer mode: `-PdemoDirector=true` plays a scripted, animated conversation (the promo
        // trailer) instead of the static screenshot seed. It IMPLIES seedDemo — it reuses every demo seam
        // (no-op transport, permission-gate skip, no MeshService, `demo_route`) — so turning it on lights
        // those up for free. Debug-only; the director + seeder live in src/debug (see DemoWiring).
        val demoDirector = (project.findProperty("demoDirector") as? String)?.toBoolean() == true
        val seedDemo = (project.findProperty("seedDemo") as? String)?.toBoolean() == true || demoDirector
        buildConfigField("boolean", "SEED_DEMO", seedDemo.toString())
        buildConfigField("boolean", "DEMO_DIRECTOR", demoDirector.toString())
        // Which seed scenario DemoSeeder/DemoDirector loads: "hiking" (default) or "festival". Only meaningful
        // when seedDemo is on; picks the persona/message/avatar set so we can shoot multiple marketing themes.
        val demoTheme = (project.findProperty("demoTheme") as? String) ?: "hiking"
        buildConfigField("String", "DEMO_THEME", "\"$demoTheme\"")
        // Internet (spool) relay plane — the whole feature's visibility switch, ON here and, since
        // 2.4.0, in release too (ADR 064); `-PinternetPlane=true|false` overrides either way. What it
        // gates is every way *in*: the Profile row and its `relays` route, the shipped default spool's
        // one-shot seed, and `SettingsStore.spoolEnabled`, which reads false no matter what the stored
        // preference says while the flag is off — which parks `ScopeSync` (no socket), stops group-root
        // minting, and collapses every derived indicator (header cloud, per-chat relay notice, "nearby
        // only" attachment markers) to their off states, because all of them are already functions of
        // that one flow. Deliberately NOT a code strip: the classes stay in the APK (R8 only prunes the
        // `if (INTERNET_PLANE)` branches), which is what let the plane sit finished-but-dark for two
        // releases and kept the unit suite — which builds debug, so the flag is true — running the real
        // thing throughout. Both defaults live in source (the `?:` fallbacks below) rather than in
        // gradle.properties or CI, so F-Droid's rebuild — which passes no `-P` — resolves the same
        // values we shipped and stays byte-identical.
        //
        // ON is not the same as enabled. The user's own switch (`SettingsStore.spoolEnabled`, behind the
        // consent sheet) still defaults false, so a fresh 2.4.0 install seeds the default relay, shows
        // the screen, and opens no socket until someone says so.
        buildConfigField("boolean", "INTERNET_PLANE", (internetPlane ?: true).toString())
        buildConfigField("boolean", "LORA_PLANE", (loraPlane ?: true).toString())
        // The MeshCore plane is ON in every build; see `meshcorePlane` above.
        buildConfigField("boolean", "MESHCORE_PLANE", ((meshcorePlane ?: true) && (loraPlane ?: true)).toString())
        // The commons is ON here so the unit suite and the lab run the real thing; see `commons` above.
        buildConfigField("boolean", "COMMONS", (commons ?: true).toString())
        // The developer view is ON here, so a debug build can show it once its switch is on; see `devView` above.
        buildConfigField("boolean", "DEV_VIEW", (devView ?: true).toString())
        buildConfigField("boolean", "SPOOL_DIRECTORY", (spoolDirectory ?: false).toString())
        // The BLE side channel is ON in debug so a lab build airs and hears pages; see `bleSidePlane` above.
        buildConfigField("boolean", "BLE_SIDE_PLANE", (bleSidePlane ?: true).toString())
        // The GATT payload reader is ON in debug so a lab build finds and dials iPhones; see `bleGattPeers` above.
        buildConfigField("boolean", "BLE_GATT_PEERS", (bleGattPeers ?: true).toString())
        // Querying neighbours for a blob's holders is ON in debug so a lab build asks the best one; see `blobQuery` above.
        buildConfigField("boolean", "BLOB_QUERY", (blobQuery ?: true).toString())
        // The Coded PHY experiment is ON in debug so a lab build can be walk-tested; see `bleCodedPhy` above.
        buildConfigField("boolean", "BLE_CODED_PHY", (bleCodedPhy ?: true).toString())
        // The Bluetooth link boost is ON in debug so a lab build asks for HIGH while it feeds; see `bleLinkBoost` above.
        buildConfigField("boolean", "BLE_LINK_BOOST", (bleLinkBoost ?: true).toString())
        // The Bluetooth feed window is ON in debug so a lab build feeds by its receiver's reports; see `bleFeedWindow` above.
        buildConfigField("boolean", "BLE_FEED_WINDOW", (bleFeedWindow ?: true).toString())
        // The Wear OS status service is ON in debug so a lab phone serves a paired watch; see `wearStatus` above.
        buildConfigField("boolean", "WEAR_STATUS", (wearStatus ?: true).toString())
        // Its LE fallback is ON in debug so a lab phone serves a watch whose bond carries only LE; see `wearStatusLe`.
        buildConfigField("boolean", "WEAR_STATUS_LE", (wearStatusLe ?: true).toString())
        // Peer updates are ON in every APK, debug and shipped, and never in a bundle; see `peerUpdate` above.
        buildConfigField("boolean", "PEER_UPDATE", peerUpdateBuilt.toString())
        // Direct links are ON in debug so the unit suite, the lab and a lab phone run them; see `directLinks` above.
        buildConfigField("boolean", "DIRECT_LINKS", (directLinks ?: true).toString())
        // Presence keys and writing tags are ON in every build; see `blindAdvert` above.
        buildConfigField("boolean", "PRESENCE_KEYS", (presenceKeys ?: true).toString())
        buildConfigField("boolean", "BLIND_ADVERT", (blindAdvert ?: true).toString())
        // Post-quantum is ON in debug; release turns it off below. See `postQuantum` above.
        buildConfigField("boolean", "POST_QUANTUM", (postQuantum ?: true).toString())
        // Live calls, mesh calls, speech and Knit Anywhere are ON in debug so a lab build runs them; see `calls` above.
        buildConfigField("boolean", "LIVE_CALLS", liveCallsInDebug.toString())
        buildConfigField("boolean", "MESH_CALLS", meshCallsInDebug.toString())
        buildConfigField("boolean", "GROUP_MESH_CALLS", groupMeshCallsInDebug.toString())
        buildConfigField("boolean", "GROUP_LANE", groupLaneInDebug.toString())
        buildConfigField("boolean", "MESSAGE_EDITS", messageEditsInDebug.toString())
        buildConfigField("boolean", "PHOTO_ALBUMS", photoAlbumsInDebug.toString())
        buildConfigField("boolean", "IMAGE_EDITOR", imageEditorInDebug.toString())
        buildConfigField("boolean", "PTT_BUTTON", pttButtonInDebug.toString())
        buildConfigField("boolean", "GROUP_CASTS", groupCastsInDebug.toString())
        buildConfigField("boolean", "STT", sttInDebug.toString())
        // Translation is ON unless `-Ptranslate=false` or the slim preset; see `translate` above.
        buildConfigField("boolean", "TRANSLATE", translate.toString())
        buildConfigField("boolean", "KNIT_ANYWHERE", (knitAnywhere ?: true).toString())
        // Face redaction is ON unless slim; see `faceRedaction` above.
        buildConfigField("boolean", "FACE_REDACTION", faceRedactionInDebug.toString())
        // Sticker packs from other apps are ON in debug so the unit suite and a lab build run the import; see `stickerPacks`.
        buildConfigField("boolean", "STICKER_PACKS", stickerPacksInDebug.toString())
        // Fault injection for the model poison-pill's acceptance test (ADR 037):
        // `-PmodelFaultOnLoad=segv` raises SIGSEGV, `=kill` sends SIGKILL, inside ModelLoadGuard right
        // after the in-flight marker is durably written. They test opposite things: only `segv` produces
        // the native-crash evidence that latches, while `kill` is the negative control — SIGKILL is
        // recorded exactly as a force-stop is, so it must never latch. Empty (off) by default,
        // read only behind `if (BuildConfig.DEBUG)` so R8 folds it out, and forced off in release below.
        // The default lives here in source, not in gradle.properties, so F-Droid's rebuild — which
        // passes no `-P` — resolves the same OFF and stays byte-identical.
        val modelFaultOnLoad = (project.findProperty("modelFaultOnLoad") as? String).orEmpty()
        buildConfigField("String", "MODEL_FAULT_ON_LOAD", "\"$modelFaultOnLoad\"")
        // The checkout's short commit, shown in About. Empty here on purpose: only the debug variant fills
        // it (`androidComponents` below), so a release APK never carries the build machine's Git state.
        buildConfigField("String", "GIT_SHA", "\"\"")
    }

    signingConfigs {
        // Release signing — Play upload key or the public distribution key, depending on which keystore the
        // creds point at (see the loader above the android block). Missing creds → no "release" config is
        // created and the release build stays UNSIGNED, so assembleRelease still runs (and exercises R8)
        // without secrets; a key is only needed to install on a device, upload to Play, or publish a
        // GitHub Release. v1..v4 signing stay at AGP defaults, correct for both identities.
        val store = releaseSigningCred("storeFile", "STORE_FILE")
        val storePass = releaseSigningCred("storePassword", "STORE_PASSWORD")
        val alias = releaseSigningCred("keyAlias", "KEY_ALIAS")
        val keyPass = releaseSigningCred("keyPassword", "KEY_PASSWORD")
        if (store != null && storePass != null && alias != null && keyPass != null) {
            create("release") {
                storeFile = file(store)
                storePassword = storePass
                keyAlias = alias
                keyPassword = keyPass
            }
        }
    }

    buildTypes {
        release {
            // R8: shrink + optimize + OBFUSCATE (name mangling), plus unused-resource shrinking. Keep rules
            // are auto-combined from src/main/keepRules/*.keep (AGP merges them; no proguardFiles wiring
            // needed). The wire protocol survives renaming because it's kotlinx.serialization compiler-plugin
            // CBOR/JSON — map keys are baked $$serializer descriptor string literals R8 doesn't rewrite — and
            // the frozen wire/identity DTOs are pinned unrenamed in knit-r8.keep; the fail-silent reflection
            // surfaces (Tink, the tflite moderators, SQLCipher) are kept there too. isMinifyEnabled is the
            // standard R8 switch (the previous `optimization { enable }` was AGP 9's experimental *gradual-R8*
            // toggle, which needs android.r8.gradual.support — not what we want for a production release).
            // isShrinkResources strips unused res/ (optimized shrinking is automatic in AGP 9). NOTE:
            // mapping.txt (build/outputs/mapping/<variant>/) is now the deobfuscation map — retain it per
            // release to symbolicate crashes.
            isMinifyEnabled = true
            isShrinkResources = true
            // Native crash/ANR symbolication for the prebuilt .so we ship (tflite/LiteRT jni,
            // datastore_shared_counter, SQLCipher, graphics-path). AGP extracts the symbols into the AAB's
            // BUNDLE-METADATA and Play Console picks them up automatically — no manual upload. This is the
            // *native* counterpart to the mapping.txt R8 map above (which only covers Kotlin/Java frames).
            // Extraction runs the NDK's llvm-objcopy, so a matching NDK must be installed — if it's absent
            // strip/extract SILENTLY no-op (empty symbols, no build error), so the warning would persist.
            // SYMBOL_TABLE, not FULL, is deliberate: these are third-party libs compiled release with NO
            // DWARF, so FULL (--only-keep-debug) yields near-empty .dbg (.dynsym NOBITS, 0 symbols) while
            // SYMBOL_TABLE keeps the real .dynsym (function names) — 444 FUNC syms for tflite vs 0. We have
            // no first-party native code; revisit FULL only if we ever ship our own -g-compiled .so.
            // On by default for any `bundle*` task (the Play AAB); off for assembleRelease so the APK stays
            // NDK-free and byte-identical everywhere — see the nativeSymbols comment up top.
            if (nativeSymbols) {
                ndk {
                    debugSymbolLevel = "SYMBOL_TABLE"
                }
            }
            // Don't stamp the build machine's Git state into the APK. AGP otherwise writes
            // META-INF/version-control-info.textproto containing the local checkout's HEAD revision (or
            // `NO_SUPPORTED_VCS_FOUND` when built outside a Git work tree), which makes the packaged bytes
            // a function of *how the builder obtained the source*. It is the one difference that survived
            // an otherwise byte-identical rebuild of this commit inside F-Droid's buildserver container —
            // 1 differing entry out of 185 — and it would fail their rebuild-and-compare verification.
            // The feature only feeds Play Console's "see the code" crash links; mapping.txt still
            // symbolicates, and the source is public and tagged, so nothing real is lost.
            vcsInfo {
                include = false
            }
            // Never build a demo-seeded release, even with `-PseedDemo=true` — demo mode is debug-only and
            // its classes ship only in src/debug. Overrides the defaultConfig SEED_DEMO/DEMO_DIRECTOR fields.
            buildConfigField("boolean", "SEED_DEMO", "false")
            buildConfigField("boolean", "DEMO_DIRECTOR", "false")
            // The Internet-relay plane is introduced at 2.4.0, so a shipped artifact no longer hides it
            // (ADR 064) — the release default now agrees with debug, and `-PinternetPlane=false` is what
            // takes it back out. The user still opts in: the plane ships visible and switched off.
            //
            // The LoRa plane is introduced at 2.5.0 (ADR 2026-09.6gtm) and the two flags are a pair again;
            // `-PloraPlane=false` produces the dark artifact 2.3.0–2.4.x shipped. Same posture as above:
            // visible and reachable, switched off, and inert until the user pairs a Meshtastic board.
            buildConfigField("boolean", "INTERNET_PLANE", (internetPlane ?: true).toString())
            buildConfigField("boolean", "LORA_PLANE", (loraPlane ?: true).toString())
            // The MeshCore plane is introduced: on in a shipped artifact (ADR 2026-11.gsqu's 2026-11-22 amendment).
            buildConfigField("boolean", "MESHCORE_PLANE", ((meshcorePlane ?: true) && (loraPlane ?: true)).toString())
            // The commons is introduced at 2.11.0: on in a shipped artifact, off in the slim APK.
            // Staging and nonMinifiedRelease inherit this through initWith.
            buildConfigField("boolean", "COMMONS", (commons ?: true).toString())
            // The developer view is not shipped: `-PdevView=true` lights it for a testers' build.
            buildConfigField("boolean", "DEV_VIEW", (devView ?: false).toString())
            // Post-quantum is built, not yet shipped on (the pqxdh contract's revision 43): OFF here and in staging and
            // nonMinifiedRelease; `-PpostQuantum=true` builds a release with it. The release CI jobs check it stays off.
            buildConfigField("boolean", "POST_QUANTUM", (postQuantum ?: false).toString())
            buildConfigField("boolean", "SPOOL_DIRECTORY", (spoolDirectory ?: false).toString())
            // The BLE side channel is introduced: on in a shipped artifact.
            buildConfigField("boolean", "BLE_SIDE_PLANE", (bleSidePlane ?: true).toString())
            // Finding iPhones through their GATT payload is introduced: on in a shipped artifact.
            buildConfigField("boolean", "BLE_GATT_PEERS", (bleGattPeers ?: true).toString())
            // Querying for a blob's holders is introduced: a shipped artifact answers and asks.
            buildConfigField("boolean", "BLOB_QUERY", (blobQuery ?: true).toString())
            // The Coded PHY is introduced: on in a shipped artifact.
            buildConfigField("boolean", "BLE_CODED_PHY", (bleCodedPhy ?: true).toString())
            // The Bluetooth link boost is introduced: a shipped artifact asks for HIGH while it feeds.
            buildConfigField("boolean", "BLE_LINK_BOOST", (bleLinkBoost ?: true).toString())
            // The Bluetooth feed window is introduced: a shipped artifact feeds by its receiver's reports.
            buildConfigField("boolean", "BLE_FEED_WINDOW", (bleFeedWindow ?: true).toString())
            // The Wear OS status service is introduced: on in a shipped artifact, serving while Settings › Watch is on.
            buildConfigField("boolean", "WEAR_STATUS", (wearStatus ?: true).toString())
            // Its LE fallback and pause advert are not shipped: a shipped artifact serves RFCOMM alone.
            buildConfigField("boolean", "WEAR_STATUS_LE", (wearStatusLe ?: false).toString())
            // Peer updates are ON in a shipped APK, the slim one included; see `peerUpdate` above.
            buildConfigField("boolean", "PEER_UPDATE", peerUpdateBuilt.toString())
            // Direct links are introduced at 2.11.0: on in a shipped artifact, off in the slim APK.
            buildConfigField("boolean", "DIRECT_LINKS", (directLinks ?: true).toString())
            // Presence keys shipped ahead of the writer in 2.12.0 (release N); writing tags is release N+1: both on in a
            // shipped artifact (ADR 2026-11.xp6d's 2026-11-22 amendment).
            buildConfigField("boolean", "PRESENCE_KEYS", (presenceKeys ?: true).toString())
            buildConfigField("boolean", "BLIND_ADVERT", (blindAdvert ?: true).toString())
            // Live calls, mesh calls, Knit Anywhere and speech are introduced: on in a shipped artifact, which packages
            // WebRTC, core-telecom and Moonshine (see `calls` above).
            buildConfigField("boolean", "LIVE_CALLS", liveCallsInRelease.toString())
            buildConfigField("boolean", "MESH_CALLS", meshCallsInRelease.toString())
            // Group mesh calls are introduced at 2.14.0-alpha.0: on in a shipped artifact, off with mesh calls (the slim
            // APK); see `groupMeshCalls` above. Their Wi-Fi Direct lane follows them since 2.14.0-alpha.0; see `groupLane`.
            buildConfigField("boolean", "GROUP_MESH_CALLS", groupMeshCallsInRelease.toString())
            buildConfigField("boolean", "GROUP_LANE", groupLaneInRelease.toString())
            buildConfigField("boolean", "MESSAGE_EDITS", messageEditsInRelease.toString())
            buildConfigField("boolean", "PHOTO_ALBUMS", photoAlbumsInRelease.toString())
            buildConfigField("boolean", "IMAGE_EDITOR", imageEditorInRelease.toString())
            buildConfigField("boolean", "PTT_BUTTON", pttButtonInRelease.toString())
            // Group casts (ADR 2026-12.f92p) follow group mesh calls since 2.14.0-alpha.1; see `groupCasts`.
            buildConfigField("boolean", "GROUP_CASTS", groupCastsInRelease.toString())
            buildConfigField("boolean", "STT", sttInRelease.toString())
            // Translation is introduced at 2.11.0: on in a shipped artifact, off in the slim APK; see `translate` above.
            buildConfigField("boolean", "TRANSLATE", translate.toString())
            buildConfigField("boolean", "KNIT_ANYWHERE", (knitAnywhere ?: true).toString())
            // Face redaction is introduced at 2.13.0: on in a shipped artifact, off in the slim APK; see `faceRedaction` above.
            buildConfigField("boolean", "FACE_REDACTION", faceRedactionInRelease.toString())
            // Sticker packs from other apps are introduced at 2.15.0: on in a shipped artifact; see `stickerPacks`.
            buildConfigField("boolean", "STICKER_PACKS", stickerPacksInRelease.toString())
            // Never ship a fault injector, whatever `-PmodelFaultOnLoad` said.
            buildConfigField("String", "MODEL_FAULT_ON_LOAD", "\"\"")
            // Unsigned when no keystore.properties / KNIT_UPLOAD_* creds are present (see signingConfigs).
            signingConfig = signingConfigs.findByName("release")
        }
        debug {
            // The two pseudolocales, en-XA (accented, about 40 % longer) and ar-XB (mirrored, right to left), so a screen is
            // checked against long and right-to-left text before any translation exists: the screenshot tests render
            // every preview under both (`ScreenshotPreviews.kt`), and Settings › Apps › Knit › Language offers them on a
            // debug build. Debug-only, so the release APK, and F-Droid's rebuild of it, do not change.
            isPseudoLocalesEnabled = true
            // See the debugAbis comment above the android block for why this is debug-only and why
            // x86_64 is not optional. Empty (`-Pknit.debugAbis=`) leaves the default four-ABI packaging.
            if (debugAbis.isNotEmpty()) {
                ndk {
                    abiFilters += debugAbis
                }
            }
        }
        create("staging") {
            // Inherit release's R8 shrink/optimize + resource shrinking + the SEED_DEMO=false override.
            initWith(getByName("release"))
            // …but sign with the debug keystore (AGP auto-creates this config; always present, no secrets).
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
        // Release-shaped but unminified, and profileable so macrobenchmark can read ART's profile back out.
        // Exists only under `-Pknit.baselineProfile=true`; see the flag's comment above the android block.
        if (baselineProfileGen) {
            create("nonMinifiedRelease") {
                initWith(getByName("release"))
                isMinifyEnabled = false
                isShrinkResources = false
                // Not debuggable — a debuggable app is never ahead-of-time compiled, so ART would collect a
                // profile that does not describe how the shipped app actually runs. `profileable` is the
                // release-safe half of that: it opens the profile to the shell and nothing else.
                isProfileable = true
                signingConfig = signingConfigs.getByName("debug")
                matchingFallbacks += "release"
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    lint {
        // Android Lint warnings are build errors, like the Kotlin compiler's below: the module was brought to
        // zero warnings, so a new one fails `./gradlew lint` (the Stop hook, both CIs) instead of joining a
        // report nobody reads. A deliberate exception is suppressed at its site (`@SuppressLint` /
        // `tools:ignore`) with a one-line reason, or in lint.xml when it has no site. lintVital (assembleRelease)
        // checks only fatal issues, so this cannot break the F-Droid rebuild.
        //
        // `-Pknit.warningsAsErrors=false` turns it back into warnings, the same escape hatch as the Kotlin flag.
        lintConfig = file("lint.xml")
        warningsAsErrors =
            providers
                .gradleProperty("knit.warningsAsErrors")
                .map(String::toBoolean)
                .orElse(true)
                .get()
    }
    androidResources {
        // On-device model files must stay uncompressed so TFLite can mmap them from the APK.
        noCompress += listOf("tflite")
        // Android 13+ lists the app's languages under Settings › Apps › Knit › Language: AGP writes the locale config
        // from the res/values-<locale>/ directories, with res/resources.properties naming the default one's language.
        // Derived from the tree alone, so the release build stays byte-reproducible.
        generateLocaleConfig = true
    }

    // AGP otherwise embeds a "Dependency metadata" blob (a compressed, signed dependency list, for Play's
    // use) into the APK signing block at SIGN time — it is absent from the unsigned build, which is why
    // F-Droid's rebuild + apksigcopier check passes while its `check apk` scan of our *signed* release
    // rejects the extra signing block. Off for the APK (the F-Droid / off-Play / app-share artifact); the
    // block is also non-reproducible, so it would fail byte-verification even if the scan allowed it. Left
    // ON for the Play AAB (includeInBundle) — Play Console reads it for dependency-vulnerability alerts, and
    // Google never sees the raw AAB signing block the way F-Droid scans the APK.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = true
    }

    packaging {
        jniLibs {
            // On the APK path nativeSymbols is off, so there is no NDK, and AGP's strip step then degrades
            // SILENTLY (it warns and packages the .so as-is). Opt out of stripping *explicitly* instead, so
            // the packaged bytes are identical whether or not the build machine happens to have an NDK —
            // that determinism is what makes F-Droid's rebuild-and-byte-compare verification possible.
            // Costs ~nothing in APK size: every .so we ship is a third-party release build (LiteRT,
            // SQLCipher, datastore-shared-counter, graphics-path, CameraX) that upstream already stripped.
            if (!nativeSymbols) keepDebugSymbols += "**/*.so"
        }
    }

    testOptions {
        val skipMeshLab =
            providers
                .gradleProperty("knit.skipMeshLab")
                .map(String::toBoolean)
                .orElse(false)
                .get()
        val labChaos = providers.gradleProperty("knit.labChaos").orNull
        val labBoards =
            providers
                .gradleProperty("knit.labBoards")
                .map(String::toBoolean)
                .orElse(false)
                .get()
        val labChaosRuns = providers.gradleProperty("knit.labChaosRuns").orNull
        val previewStrings = providers.gradleProperty("knit.previewStrings").orNull
        val previewLayout = providers.gradleProperty("knit.previewLayout").orNull
        val wireVectors = rootProject.layout.projectDirectory.dir("vectors")
        val writeVectors = providers.environmentVariable("KNIT_WRITE_VECTORS").orElse("")
        // Run instrumentation tests under Android Test Orchestrator (each test in its own process; combined
        // with the `clearPackageData` runner arg above). Only affects LOCAL connectedDebugAndroidTest —
        // FTL injects its own orchestrator via `--use-orchestrator`. animationsDisabled stabilizes UI tests.
        execution = "ANDROIDX_TEST_ORCHESTRATOR"
        animationsDisabled = true
        unitTests {
            // Robolectric runs the JVM Room/DAO + migration tests (finding #5): it reads AGP's merged
            // manifest/resources config and supplies a Context + framework SQLite so in-memory Room
            // executes the real eviction/GC SQL. See app/src/test/java/app/getknit/knit/data/ and
            // app/src/test/resources/robolectric.properties.
            isIncludeAndroidResources = true
            isReturnDefaultValues = true

            // Robolectric 4.17 needs the JPMS escapes Robolectric documents for JDK 17+ — without them
            // EVERY Robolectric test dies in setUpApplicationState with "Failed to interact with raw
            // FileDescriptor internals" (AndroidInterceptors reflects into jdk.internal.access, which
            // java.base does not open to the unnamed module). 4.16.x needed none of this; SDK 37's
            // ApplicationSharedMemory is what walks into the interceptor. This is Robolectric's own
            // published list, kept verbatim so it can be diffed against the docs on the next bump.
            all { test ->
                // `-Pknit.skipMeshLab=true` drops the mesh-in-a-box scenarios (app/src/test/.../mesh/lab/)
                // from the run. They are wall-clock convergence waits (MeshLab.AWAIT_MS) and Kover's
                // instrumentation slows the suite ~3x, so the coverage job ran them into their timeouts,
                // failed testDebugUnitTest, and never produced a report; test:mesh-lab already runs them
                // three times uninstrumented. `--tests` cannot express an exclude, hence the property.
                if (skipMeshLab) test.filter.excludeTestsMatching("app.getknit.knit.mesh.lab.*")
                // `-Pknit.previewStrings=<dir>` runs PreviewStringsTest, which records the strings each preview reads
                // for scripts/weblate-screenshots.py; it is no check, so every other run leaves it out.
                if (previewStrings == null) {
                    test.filter.excludeTestsMatching("app.getknit.knit.ui.preview.PreviewStringsTest")
                } else {
                    test.systemProperty("knit.previewStrings", previewStrings)
                }
                // `-Pknit.previewLayout=<dir>` runs PreviewClippingTest, the layout audit scripts/preview-layout-audit.py
                // drives (CI's preview-layout job); it needs the script's manifest, so every other run leaves it out.
                if (previewLayout == null) {
                    test.filter.excludeTestsMatching("app.getknit.knit.ui.preview.PreviewClippingTest")
                } else {
                    test.systemProperty("knit.previewLayout", previewLayout)
                    // A preview that formats an absolute time uses the JVM's zone; pin it as the screenshot tasks do.
                    test.systemProperty("user.timezone", "UTC")
                }
                // `-Pknit.labBoards=true` gives every mesh-lab node a LoRa board (MeshLab.BOARDS_ENV, ADR
                // 2026-10.x9fa), so each scenario also runs with compact DMs and ticks racing its signed copies.
                // Passed as the env var MeshLab reads, and declared an input so a boards run is never answered
                // from a plain run's up-to-date or cached result. It leaves out [labClassesNotBoardReady].
                if (labBoards) {
                    test.environment("KNIT_LAB_BOARDS", "1")
                    test.inputs.property("knitLabBoards", true)
                    labClassesNotBoardReady.forEach { test.filter.excludeTestsMatching("app.getknit.knit.mesh.lab.$it") }
                }
                // `-Pknit.labChaos=<seed|random>` (+ `-Pknit.labChaosRuns=<n>`) turns on the mesh lab's seeded
                // scheduling noise (mesh/lab/LabChaos.kt; scripts/lab-chaos.sh). A system property is a Test
                // input, so a chaos run is never answered from a plain run's up-to-date or cached result.
                labChaos?.let { test.systemProperty("knit.labChaos", it) }
                labChaosRuns?.let { test.systemProperty("knit.labChaosRuns", it) }
                // The wire vectors (vectors/, ADR 2026-09.fzh7) are read from disk, not the classpath, so Gradle
                // cannot see them: without this a synced ios-emitted-v1.json leaves the task UP-TO-DATE and the
                // last green result stands. KNIT_WRITE_VECTORS flips the vector tests into write mode.
                test.inputs
                    .dir(wireVectors)
                    .withPropertyName("wireVectors")
                    .withPathSensitivity(PathSensitivity.RELATIVE)
                test.inputs.property("knitWriteVectors", writeVectors)
                test.jvmArgs(
                    "--add-opens=java.base/java.lang=ALL-UNNAMED",
                    "--add-opens=java.base/java.util=ALL-UNNAMED",
                    "--add-opens=java.base/java.io=ALL-UNNAMED",
                    "--add-opens=java.base/java.net=ALL-UNNAMED",
                    "--add-opens=java.base/java.security=ALL-UNNAMED",
                    "--add-opens=java.base/java.text=ALL-UNNAMED",
                    "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED",
                    "--add-opens=java.desktop/java.awt.font=ALL-UNNAMED",
                    "--add-opens=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED",
                )
                // Gradle's Test default is -Xmx512m, and the suite outgrew it: pipeline 860's test:unit GC-thrashed
                // until pure virtual-time tests tripped runTest's 60 s wall-clock timeout, and the job hit its
                // hour. Kept modest on purpose: the CI runners include a workstation that is also in daily use,
                // and this fork's RSS is the heap plus ~0.75 GB of uncapped Metaspace (Robolectric's android-all).
                test.maxHeapSize = "1g"
                // A fresh fork every 100 classes (the suite is ~700), because a fork never gives MockK's memory back.
                // MockK 1.14.11 keeps every mock it makes, and every scratch mock an `every`/`verify` block records:
                // the stub its weak-keyed handler map holds as the value keeps the proxy's cancel lambda
                // (`disposeRoutine`), which holds the key, the mock itself. `clearAllStubsFromMemory()` frees none of
                // them (it drops a WeakRef that is not Disposable, and scratch mocks are never registered), so no test
                // can clean up after itself. One fork for the whole suite reached 102k live stubs and died of an
                // OutOfMemoryError in its last classes (CI run 41250619065); at 150 the fork holding the mesh lab
                // still peaked at 876 MB live.
                test.forkEvery = 100
                // Test JVMs side by side ([unitTestForks]). Gradle splits the classes across the forks, so only a host resource
                // shared between classes (a fixed port, a fixed file) could collide; scripts/lab-chaos.sh and unit-stress.sh
                // already run the suite's classes in parallel JVMs. Gradle deals the classes out in turn, whatever each takes,
                // so one fork can run alone for minutes at the end: `unitTests` (below) balances a full run by duration.
                test.maxParallelForks = unitTestForks
                // `-Pknit.meshSim=<seed>` runs the mobility simulator's outings (app/src/test/.../mesh/sim/*SimTest):
                // each takes the minutes of wall clock it simulates and reports what the mesh did (FieldSimTest, the
                // walk and radio alone, takes seconds), so it is a measurement and no check, and every other run leaves
                // it out. `knit.meshSimWalkers` and `knit.meshSimMinutes` size the outing; `knit.meshSimHeap` (say
                // `4g`) lifts the fork's heap for a crowd the 1 GiB above cannot hold. `knit.meshSimInbound` (`phone`
                // or a count) bounds each router's inbound queue as a phone's is; `knit.meshSimSettleMinutes` watches
                // custody parity after the gather; `knit.meshSimGather=false` ends the outing at the walk and `walk`
                // has everyone walk to a meeting point instead of laying the gather's links; `knit.meshSimFieldM` sets
                // the field's side;
                // `knit.meshSimRadio` names the radio that makes its links (`disc` unless set); `knit.meshSimMotion`,
                // `knit.meshSimGroups` and `knit.meshSimFriends` how the walkers move, the groups they walk in and whom
                // they DM (`rwp`, threes and their own group unless set), and `knit.meshSimAwayShare` the share of a
                // circle's DMs that go to its other groups (a half unless set); `knit.meshSimArrivalMinutes`,
                // `knit.meshSimLatp` and `knit.meshSimExcursions` shape `motion=park`'s visitors; `knit.meshSimDmSeconds`,
                // `knit.meshSimRoomSeconds` and `knit.meshSimGroupSeconds` the mean gaps between one walker's DMs, room
                // posts and group-chat posts (20, 60 and none unless set), `knit.meshSimBacklog` the messages each walker
                // sent before the outing (none unless set), `knit.meshSimLoad` and `knit.meshSimLoadAuthors` the frames each
                // carries for others into it and the pool of authors they come from (none, and 20); `knit.meshSimRangeM`
                // and `knit.meshSimDropM` the metres a link is dialled and held to (25 and 35 unless set; the drop is 1.4
                // times the range when only the range is);
                // `knit.meshSimPairs`, `knit.meshSimSpeed`, `knit.meshSimLateralM`, `knit.meshSimPassDms`,
                // `knit.meshSimPassPictures`, `knit.meshSimPictureKb`, `knit.meshSimPassLoad` and `knit.meshSimPassAuthors`
                // shape PassBySimTest's sidewalk;
                // `knit.meshSimNanRangeM`, `knit.meshSimNanFail` and `knit.meshSimNanDiscoverMs` the `ble1m+nan` radio's
                // Aware reach, failed data paths and discovery median; `knit.meshSimZeroSpread=true` has the cap read no
                // carry spread; `knit.meshSimTrace` a
                // `.movements` file FieldSimTest replays. `knit.meshSimOut` (an absolute directory) and `knit.meshSimTag` say where the
                // report goes and what its name ends in. An outing is a measurement, so it runs every time it is asked:
                // never up to date, never from the cache.
                val meshSim = providers.gradleProperty("knit.meshSim").orNull
                if (meshSim == null) {
                    test.filter.excludeTestsMatching("app.getknit.knit.mesh.sim.*SimTest")
                } else {
                    test.systemProperty("knit.meshSim", meshSim)
                    val sizes = listOf("knit.meshSimWalkers", "knit.meshSimMinutes")
                    val shapes =
                        listOf(
                            "knit.meshSimInbound",
                            "knit.meshSimSettleMinutes",
                            "knit.meshSimGather",
                            "knit.meshSimRadio",
                            "knit.meshSimMotion",
                            "knit.meshSimGroups",
                            "knit.meshSimFriends",
                            "knit.meshSimAwayShare",
                            "knit.meshSimTrace",
                            "knit.meshSimFieldM",
                            "knit.meshSimArrivalMinutes",
                            "knit.meshSimLatp",
                            "knit.meshSimExcursions",
                            "knit.meshSimDmSeconds",
                            "knit.meshSimRoomSeconds",
                            "knit.meshSimGroupSeconds",
                            "knit.meshSimBacklog",
                            "knit.meshSimLoad",
                            "knit.meshSimLoadAuthors",
                            "knit.meshSimRangeM",
                            "knit.meshSimDropM",
                            "knit.meshSimPairs",
                            "knit.meshSimSpeed",
                            "knit.meshSimLateralM",
                            "knit.meshSimPassDms",
                            "knit.meshSimPassPictures",
                            "knit.meshSimPictureKb",
                            "knit.meshSimPassLoad",
                            "knit.meshSimPassAuthors",
                            "knit.meshSimNanRangeM",
                            "knit.meshSimNanFail",
                            "knit.meshSimNanDiscoverMs",
                            "knit.meshSimZeroSpread",
                        )
                    (sizes + shapes + listOf("knit.meshSimOut", "knit.meshSimTag")).forEach { key ->
                        providers.gradleProperty(key).orNull?.let { test.systemProperty(key, it) }
                    }
                    test.outputs.upToDateWhen { false }
                    test.outputs.cacheIf { false }
                    providers.gradleProperty("knit.meshSimHeap").orNull?.let { test.maxHeapSize = it }
                }
                // A build-cache hit (the workstation's local cache, GitLab CI's) restores an earlier run's results and
                // runs no test. Never for these runs: a chaos seed and a simulator outing are draws, not build products,
                // and the preview recorders and KNIT_WRITE_VECTORS write files outside the task's outputs, which a hit
                // never writes. Each is still a Test input, so a plain run's results never answer one either.
                val uncacheable =
                    listOfNotNull(
                        labChaos?.let { "a mesh-lab chaos draw" },
                        meshSim?.let { "a mesh-simulator outing" },
                        previewStrings?.let { "it records preview strings into $it" },
                        previewLayout?.let { "it audits preview layout into $it" },
                        "it writes the wire vectors".takeIf { writeVectors.get().isNotEmpty() },
                    )
                if (uncacheable.isNotEmpty()) test.outputs.doNotCacheIf(uncacheable.joinToString()) { true }
            }
        }

        // Gradle Managed Device: a headless emulator Gradle provisions/boots/tears down itself, so
        // `./gradlew :app:pixel7api33DebugAndroidTest -PseedDemo=true` runs the seeded suite on an
        // emulator ONLY — it never touches whatever physical lab devices are attached to adb (which
        // plain `connectedDebugAndroidTest` would). Pixel 7 @ API 33 mirrors the FTL matrix's middle
        // device (cheetah@33 is a Pixel 7). `aosp-atd` = the Automated Test Device image: headless,
        // GMS-stripped, fastest for UI tests — and the app uses no GMS, so nothing is lost.
        managedDevices {
            localDevices {
                create("pixel7api33") {
                    device = "Pixel 7"
                    apiLevel = 33
                    systemImageSource = "aosp-atd"
                }
                // Headless emulator for the accessibility suite (app.getknit.knit.a11y): the Compose ATF
                // checks are @RequiresApi(34), so they need an API-34+ device — pixel7api33 is too old and
                // just skips them (@SdkSuppress). Run: `./gradlew :app:pixel8api34DebugAndroidTest
                // -PseedDemo=true -Pandroid.testInstrumentationRunnerArguments.package=app.getknit.knit.a11y`.
                // aosp-atd (headless, GMS-stripped) is fine — ATF is a pure library; fall back to "aosp" if
                // the ATD image isn't published for 34.
                create("pixel8api34") {
                    device = "Pixel 8"
                    apiLevel = 34
                    systemImageSource = "aosp-atd"
                }
            }
        }
    }

    sourceSets {
        // Serve the exported Room schemas (app/schemas/) as DEBUG-variant assets so MigrationTestHelper can
        // load them under Robolectric — it reads the schema from context.assets/<db-class>/<version>.json, and
        // Robolectric serves the merged *debug* assets (unit tests run against the debug variant), but not the
        // `test` source set's own assets. Scoped to debug, so the ~15 KB schema JSON never ships in release.
        // See KnitDatabaseMigrationTest.
        getByName("debug") {
            assets.directories.add("schemas")
        }
        // The repo-root vectors as instrumented-test assets, so ArtTextSemanticsTest replays name-key-v1.json on ART
        // (ADR 2026-10.2kfr). Test APK only; nothing here reaches a shipped build.
        getByName("androidTest") {
            assets.directories.add("../vectors")
        }
        // The `staging` build type is release-with-R8 signed by the debug key (device testing only). It has
        // no src/staging, so reuse the release variant's no-op DemoWiring stub for the two src/main demo
        // seams (seedDemoIfEnabled / demoTransportOrNull) — staging must not demo-seed, exactly like release.
        getByName("staging") {
            kotlin.directories.add("src/release/java")
        }
        // Same reason as staging: no src/nonMinifiedRelease, so take release's no-op DemoWiring stub. The
        // profile is deliberately collected against the real, un-seeded app — the demo seams live in
        // src/debug and would put code in the profile that the shipped APK does not contain.
        if (baselineProfileGen) {
            getByName("nonMinifiedRelease") {
                kotlin.directories.add("src/release/java")
            }
        }
    }
}

// The checkout's short commit for About's Build section — DEBUG ONLY (ADR 2026-09.6eb6's amendment). A
// release, staging or nonMinifiedRelease APK keeps defaultConfig's empty GIT_SHA: F-Droid rebuilds the
// release from a tree with no `.git` and byte-compares it against ours, which is the same reason
// `vcsInfo { include = false }` is set; a release's version already names its tag. Read through a
// ValueSource that the debug variant's field holds lazily, so `git` runs only when a debug BuildConfig is
// generated (never at configuration time, so the configuration cache is not keyed on HEAD), and a checkout
// with no Git — or no `git` on the PATH — yields an empty string rather than a failed build.
abstract class GitShortSha : ValueSource<String, GitShortSha.Params> {
    interface Params : ValueSourceParameters {
        val repoDir: DirectoryProperty
    }

    @get:Inject
    abstract val execOperations: ExecOperations

    override fun obtain(): String =
        runCatching {
            val repo =
                parameters.repoDir.asFile
                    .get()
                    .absolutePath
            val out = ByteArrayOutputStream()
            val result =
                execOperations.exec {
                    commandLine("git", "-C", repo, "rev-parse", "--short", "HEAD")
                    standardOutput = out
                    errorOutput = ByteArrayOutputStream()
                    isIgnoreExitValue = true
                }
            if (result.exitValue == 0) out.toString(Charsets.UTF_8).trim() else ""
        }.getOrDefault("")
}

val gitShortSha =
    providers.of(GitShortSha::class.java) {
        parameters.repoDir.set(rootProject.layout.projectDirectory)
    }

androidComponents {
    onVariants(selector().withBuildType("debug")) { variant ->
        variant.buildConfigFields?.put(
            "GIT_SHA",
            gitShortSha.map { BuildConfigField("String", "\"$it\"", "Short commit of the checkout; debug only") },
        )
    }
    // What a build with voice calls adds beyond main (see `calls` up top): the call screen's manifest entries, the keep
    // rules libwebrtc's native half needs, and the speech model's download service and Moonshine's keep rule; and the
    // face detector's model for one with face redaction (see `faceRedaction`); and the sticker-pack import's activity for
    // one with sticker packs (see `stickerPacks`). The runtime is the dependencies block's; these follow the same flags.
    // `keepRules` is @Incubating in AGP 9; it is the only per-variant door for a keep-rules directory.
    @Suppress("UnstableApiUsage")
    onVariants { variant ->
        val debug = variant.buildType == "debug"
        if (if (debug) callsInDebug else callsInRelease) variant.sources.manifests.addStaticManifestFile("src/calls/AndroidManifest.xml")
        if (if (debug) pttButtonInDebug else pttButtonInRelease) {
            variant.sources.manifests.addStaticManifestFile(
                "src/ptt/AndroidManifest.xml",
            )
        }
        if (if (debug) liveCallsInDebug else liveCallsInRelease) {
            variant.sources.keepRules?.addStaticSourceDirectory(
                "src/liveCalls/keepRules",
            )
        }
        if (if (debug) sttInDebug else sttInRelease) {
            variant.sources.manifests.addStaticManifestFile("src/stt/AndroidManifest.xml")
            variant.sources.keepRules?.addStaticSourceDirectory("src/stt/keepRules")
        }
        if (if (debug) faceRedactionInDebug else faceRedactionInRelease) {
            variant.sources.assets?.addStaticSourceDirectory("src/faceRedaction/assets")
        }
        if (peerUpdateBuilt) {
            variant.sources.manifests.addStaticManifestFile("src/peerUpdate/AndroidManifest.xml")
        }
        if (if (debug) stickerPacksInDebug else stickerPacksInRelease) {
            variant.sources.manifests.addStaticManifestFile("src/stickerPacks/AndroidManifest.xml")
        }
    }
}

// ARSCLib's jar carries its own copies of six platform classes (org.xmlpull.v1.*, android.util.AttributeSet,
// android.content.res.XmlResourceParser). Packaged, they reach R8 as program classes that shadow the platform's: R8
// renamed them and reasoned about them as a closed world, and three times that broke the first vector drawable of a
// minified build (ADRs 012 and 050, GitHub #59: 2.11.0-alpha.1 crashed at its first frame). The platform's copy is the
// one that loads on a phone anyway, so this transform drops every class the compile SDK's android.jar defines from each
// plain jar an app variant packages, and R8 resolves them as library classes. Unit-test classpaths keep the copies, and
// an AAR's classes are not seen: scripts/r8-platform-gate.sh still fails a release whose mapping renames a platform
// class, wherever it came from.
val platformCopiesStripped: Attribute<Boolean> = Attribute.of("app.getknit.platformCopiesStripped", Boolean::class.javaObjectType)

abstract class StripPlatformCopies : TransformAction<StripPlatformCopies.Params> {
    interface Params : TransformParameters {
        @get:InputFiles
        @get:PathSensitive(PathSensitivity.NONE)
        val bootClasspath: ConfigurableFileCollection
    }

    @get:InputArtifact
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val jar: Provider<FileSystemLocation>

    override fun transform(outputs: TransformOutputs) {
        val platform =
            parameters.bootClasspath.files.flatMapTo(HashSet()) { boot ->
                ZipFile(boot).use { zip ->
                    zip
                        .entries()
                        .asSequence()
                        .map { it.name }
                        .filter { it.endsWith(".class") }
                        .toList()
                }
            }
        val input = jar.get().asFile
        ZipFile(input).use { zip ->
            val entries = zip.entries().toList()
            if (entries.none { it.name in platform }) {
                outputs.file(jar)
                return
            }
            // Entry order and times are the input's, so the output is as reproducible as the jar it came from.
            ZipOutputStream(outputs.file("${input.nameWithoutExtension}-platform-stripped.jar").outputStream().buffered()).use { out ->
                for (entry in entries.filterNot { it.name in platform }) {
                    out.putNextEntry(ZipEntry(entry.name).apply { time = entry.time })
                    zip.getInputStream(entry).use { it.copyTo(out) }
                    out.closeEntry()
                }
            }
        }
    }
}

dependencies {
    attributesSchema { attribute(platformCopiesStripped) }
    artifactTypes.maybeCreate(ArtifactTypeDefinition.JAR_TYPE).attributes.attribute(platformCopiesStripped, false)
    registerTransform(StripPlatformCopies::class) {
        from
            .attribute(
                ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE,
                ArtifactTypeDefinition.JAR_TYPE,
            ).attribute(platformCopiesStripped, false)
        to
            .attribute(
                ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE,
                ArtifactTypeDefinition.JAR_TYPE,
            ).attribute(platformCopiesStripped, true)
        parameters.bootClasspath.from(androidComponents.sdkComponents.bootClasspath)
    }
}

androidComponents {
    onVariants { variant -> variant.runtimeConfiguration.attributes.attribute(platformCopiesStripped, true) }
}

// Guards against building an APK whose moderation models are Git LFS pointer stubs (or otherwise
// truncated). This used to be a live hazard: `*.tflite` was tracked in Git LFS, and any checkout without a
// working LFS client — notably F-Droid's buildserver, which has no LFS support — silently substitutes a
// ~130-byte pointer file. Both moderators catch an unreadable model and degrade to allow-all *by design*
// (see NsfwImageModerator/MlTextModerator), so nothing downstream would ever complain; the app would just
// ship with moderation quietly disabled. The models are plain Git blobs now (see .gitattributes), which
// makes that impossible from a normal clone — this keeps it impossible from an abnormal one.
val checkModerationModels =
    tasks.register("checkModerationModels") {
        description = "Fails the build if a bundled .tflite model (moderation, or the face detector) is missing or a stub."
        // Resolved to plain Files and a Provider HERE, at configuration time, and captured by value below:
        // a doLast lambda that reached out to a script-level property instead would pull the build-script
        // object into the configuration cache, which cannot serialize it (org.gradle.configuration-cache
        // is on — see gradle.properties).
        // Each model with the least it can weigh. The face detector is small (~240 KB) and, read as a stub, would cover
        // no faces at all; it is checked only where it is packaged.
        val models =
            listOf("nsfw.tflite", "toxicity.tflite").map {
                layout.projectDirectory.file("src/main/assets/moderation/$it").asFile to 1_000_000L
            } +
                listOfNotNull(
                    (layout.projectDirectory.file("src/faceRedaction/assets/redact/face_detection_yunet_2026may.tflite").asFile to 200_000L)
                        .takeIf { faceRedaction },
                )
        val stamp = layout.buildDirectory.file("tmp/checkModerationModels.stamp")
        inputs.files(models.map { it.first }).withPropertyName("moderationModels")
        outputs.file(stamp)
        doLast {
            models.forEach { (model, least) ->
                if (!model.isFile) {
                    throw GradleException("Moderation model missing: $model")
                }
                val head = model.inputStream().use { String(it.readNBytes(48), Charsets.US_ASCII) }
                if (head.startsWith("version https://git-lfs")) {
                    throw GradleException(
                        "Moderation model $model is a Git LFS pointer, not the real model. " +
                            "This repo no longer uses LFS for *.tflite — re-checkout the file " +
                            "(git checkout -- ${model.name}) or fetch it from a full clone.",
                    )
                }
                if (model.length() < least) {
                    throw GradleException(
                        "Model $model is only ${model.length()} bytes — expected >= $least. " +
                            "A truncated model would silently disable what it runs (moderation, or covering faces).",
                    )
                }
            }
            stamp
                .get()
                .asFile
                .apply { parentFile.mkdirs() }
                .writeText("ok")
        }
    }

tasks.named("preBuild") { dependsOn(checkModerationModels) }

// Compose preview screenshot tests render in a forked JVM, and some previews format an absolute time with that
// JVM's zone and locale (the pause deadline, message-details stamps, profile and Your mesh dates): rendered
// under another TZ, twelve images moved. Pin both so a reference matches on every machine. Both screenshot
// tasks are `Test`s.
//
// The fork's heap is raised past Gradle's 512 MiB default because the renderer leaks: every preview leaves its
// layoutlib resource maps and Compose tooling `ViewInfo`s reachable, ~1.2 MiB each, so the live set climbs linearly
// to ~580 MiB over 423 previews (alpha16, the latest) and the run dies with an OutOfMemoryError near the end. The
// pseudolocale renders (`ScreenshotPreviews.kt`) doubled the count to 929, and 1 GiB ran out at the last 16, so the
// fork has 2 GiB. `forkEvery` is not the cure: the plugin runs as one JUnit engine that writes one result file, so
// each fresh fork overwrites the last one's report.
//
// Their reference PNGs are the repo's one Git LFS rule (see .gitattributes). A clone without git-lfs holds
// ~130-byte pointer files there, and every comparison would fail as an unreadable image — or an `update` would
// write real PNGs that commit as plain blobs. So both tasks refuse up front and say what is missing. The tree is
// resolved here, at configuration time, and captured by value (configuration cache; see checkModerationModels).
//
// The renderer leaks native memory too, outside anything the heap cap bounds: layoutlib's JNI side grows the fork's
// RSS by ~6 MiB a preview and never gives it back, so the full 1 013 renders peak near 8 GiB RSS on a 2 GiB heap
// (NMT, 2026-10-25) and skuld's 8 GiB job container killed the fork with SIGKILL (jobs 10277, 10303, 10352).
// `-Pknit.screenshotShard=<i>/<n>` runs one shard of the preview files, each in its own `./gradlew` and so its own
// fork. Files go to the lightest shard by their `@PreviewTest` count, heaviest first, so a new file joins a shard
// without anyone listing it. A file's previews are top-level functions, so its test class is `<File>Kt`.
val screenshotReferences =
    fileTree(layout.projectDirectory.dir("src")) { include("screenshotTest*/reference/**/*.png") }
val screenshotShardClasses: List<String>? =
    providers.gradleProperty("knit.screenshotShard").orNull?.let { spec ->
        val (index, count) = spec.split('/').map(String::toInt)
        require(count > 0 && index in 0 until count) { "knit.screenshotShard is <index>/<count>, got $spec" }
        val weighted =
            fileTree(layout.projectDirectory.dir("src/screenshotTest/kotlin")) { include("**/*.kt") }
                .files
                .mapNotNull { file ->
                    val text = file.readText()
                    val previews = Regex("^@PreviewTest", RegexOption.MULTILINE).findAll(text).count()
                    val pkg = Regex("^package (\\S+)", RegexOption.MULTILINE).find(text)?.groupValues?.get(1)
                    if (previews == 0 || pkg == null) null else "$pkg.${file.nameWithoutExtension}Kt" to previews
                }.sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
        val shards = List(count) { mutableListOf<String>() }
        val loads = IntArray(count)
        for ((cls, previews) in weighted) {
            val lightest = loads.indices.minBy { loads[it] }
            shards[lightest] += cls
            loads[lightest] += previews
        }
        shards[index]
    }
tasks.withType<Test>().configureEach {
    if (name.endsWith("ScreenshotTest")) {
        maxHeapSize = "2g"
        systemProperty("user.timezone", "UTC")
        systemProperty("user.language", "en")
        systemProperty("user.country", "US")
        screenshotShardClasses?.let { classes -> filter { classes.forEach(::includeTestsMatching) } }
        val references = screenshotReferences
        doFirst {
            val pointer =
                references.firstOrNull { png ->
                    png.inputStream().use { String(it.readNBytes(32), Charsets.US_ASCII) }.startsWith("version https://git-lfs")
                }
            if (pointer != null) {
                throw GradleException(
                    "Screenshot reference $pointer is a Git LFS pointer, not an image. The references are " +
                        "stored in Git LFS: install git-lfs, then run `git lfs install && git lfs pull`.",
                )
            }
        }
    }
}

// Mesh-lab chaos shards (scripts/lab-chaos.sh, LabChaos.kt). Gradle's forks split a run by class, never by seed, so a
// sweep of one class on n seeds ran in one JVM, one seed after another, on a 24-core box — and under chaos that JVM is
// mostly asleep in the stalls it injects. `-Pknit.labChaosShards=<k>` registers k copies of testDebugUnitTest, each
// running every selected scenario on its own slice of the seeds `knit.labChaos .. + knit.labChaosRuns - 1`, filtered by
// `knit.labChaosTests` (comma-separated `--tests` patterns: a task option binds to one task, a property to all k). With
// the configuration cache on they run in parallel, each writing build/test-results/labChaosShard<i>/. Never up to date
// and never from the build cache: a sweep is a draw, not a build product. Off unless asked for, so nothing else sees these tasks. `-Pknit.labBoards=true`
// (lab-chaos.sh --boards) gives every node a board here as in testDebugUnitTest, and leaves out the same classes.
val labChaosShards =
    providers
        .gradleProperty("knit.labChaosShards")
        .map(String::toInt)
        .orElse(0)
        .get()
if (labChaosShards > 0) {
    val firstSeed = providers.gradleProperty("knit.labChaos").get().toLong()
    val totalRuns =
        providers
            .gradleProperty("knit.labChaosRuns")
            .map(String::toInt)
            .orElse(1)
            .get()
    val patterns =
        providers
            .gradleProperty("knit.labChaosTests")
            .orElse("app.getknit.knit.mesh.lab.*")
            .get()
            .split(',')
            .map(String::trim)
            .filter(String::isNotEmpty)
    val boards =
        providers
            .gradleProperty("knit.labBoards")
            .map(String::toBoolean)
            .orElse(false)
            .get()
    var nextSeed = firstSeed
    for (i in 0 until minOf(labChaosShards, totalRuns)) {
        val runs = totalRuns / labChaosShards + if (i < totalRuns % labChaosShards) 1 else 0
        val seed = nextSeed
        nextSeed += runs
        tasks.register<Test>("labChaosShard$i") {
            description = "Mesh-lab scenarios under chaos on seeds $seed..${seed + runs - 1} (scripts/lab-chaos.sh)."
            group = "verification"
            // AGP registers the unit-test task once the variants exist; this action runs later, when the shard is
            // realized, and copies what `testOptions.unitTests.all` gave it (classpath, JPMS flags, heap).
            val base = tasks.named<Test>("testDebugUnitTest").get()
            testClassesDirs = base.testClassesDirs
            classpath = base.classpath
            javaLauncher.set(base.javaLauncher)
            jvmArgs(base.jvmArgs)
            maxHeapSize = base.maxHeapSize
            systemProperties(base.systemProperties)
            systemProperty("knit.labChaos", seed.toString())
            systemProperty("knit.labChaosRuns", runs.toString())
            // The shard inherits the daemon's environment, not the base task's, so a boards sweep sets the variable here.
            if (boards) environment("KNIT_LAB_BOARDS", "1")
            useJUnit()
            filter {
                patterns.forEach(::includeTestsMatching)
                if (boards) labClassesNotBoardReady.forEach { excludeTestsMatching("app.getknit.knit.mesh.lab.$it") }
                // The recorder and the layout audit run only under their -Pknit.preview* properties (as in unitTests.all).
                if (!providers.gradleProperty("knit.previewStrings").isPresent) {
                    excludeTestsMatching("app.getknit.knit.ui.preview.PreviewStringsTest")
                }
                if (!providers.gradleProperty("knit.previewLayout").isPresent) {
                    excludeTestsMatching("app.getknit.knit.ui.preview.PreviewClippingTest")
                }
                // The simulator's outings run only under -Pknit.meshSim (as in unitTests.all).
                if (!providers.gradleProperty("knit.meshSim").isPresent) {
                    excludeTestsMatching("app.getknit.knit.mesh.sim.*SimTest")
                }
            }
            outputs.upToDateWhen { false }
            outputs.doNotCacheIf("a shard's run is a draw, not a build product") { true }
        }
    }
}

// Unit-test stress shards (scripts/unit-stress.sh, the unit-test-reviewer's run). `-Pknit.unitStressShards=<k>` registers
// k copies of testDebugUnitTest filtered by `knit.unitStressTests` (comma-separated `--tests` patterns), each running the
// selected classes once in its own JVM. With the configuration cache on they run side by side, so every copy competes
// for the cores the way a loaded CI runner's work does, and each writes build/test-results/unitStressShard<i>/ — never
// testDebugUnitTest's own results, which a sibling reviewer's run may be writing at the same time. Never up to date and
// never from the build cache: every round is a new draw of the same inputs.
val unitStressShards =
    providers
        .gradleProperty("knit.unitStressShards")
        .map(String::toInt)
        .orElse(0)
        .get()
if (unitStressShards > 0) {
    val patterns =
        providers
            .gradleProperty("knit.unitStressTests")
            .get()
            .split(',')
            .map(String::trim)
            .filter(String::isNotEmpty)
    for (i in 0 until unitStressShards) {
        tasks.register<Test>("unitStressShard$i") {
            description = "Selected unit tests, copy $i of $unitStressShards running side by side (scripts/unit-stress.sh)."
            group = "verification"
            val base = tasks.named<Test>("testDebugUnitTest").get()
            testClassesDirs = base.testClassesDirs
            classpath = base.classpath
            javaLauncher.set(base.javaLauncher)
            jvmArgs(base.jvmArgs)
            maxHeapSize = base.maxHeapSize
            systemProperties(base.systemProperties)
            useJUnit()
            filter {
                patterns.forEach(::includeTestsMatching)
                // The recorder and the layout audit run only under their -Pknit.preview* properties (as in unitTests.all).
                if (!providers.gradleProperty("knit.previewStrings").isPresent) {
                    excludeTestsMatching("app.getknit.knit.ui.preview.PreviewStringsTest")
                }
                if (!providers.gradleProperty("knit.previewLayout").isPresent) {
                    excludeTestsMatching("app.getknit.knit.ui.preview.PreviewClippingTest")
                }
                // The simulator's outings run only under -Pknit.meshSim (as in unitTests.all).
                if (!providers.gradleProperty("knit.meshSim").isPresent) {
                    excludeTestsMatching("app.getknit.knit.mesh.sim.*SimTest")
                }
            }
            outputs.upToDateWhen { false }
            outputs.doNotCacheIf("a shard's run is a draw, not a build product") { true }
        }
    }
}

// The whole JVM suite, balanced by duration: `./gradlew :app:unitTests`, what .githooks/pre-push runs. testDebugUnitTest's
// forks get its classes dealt out in turn, whatever each takes, so the fork that drew the long mesh-lab and simulator
// classes ran alone for 256 of a 621-s run (2026-12-04, 4 forks, ~1,600 s of classes). Here each of [unitTestForks]
// shards is a copy of testDebugUnitTest with one fork. The classes in app/unit-test-timings.tsv (those that took 2 s or
// more) go heaviest first to the lightest shard, and every other class to the shard its name hashes to; with the
// configuration cache on the shards run side by side, so the memory is testDebugUnitTest's. Each writes
// build/test-results/unitTestShard<i>/. A class missing from the file still runs, only unbalanced: refresh the file
// with `python3 scripts/unit-timings.py` after a full run when a long class is added. A `--tests` run stays on
// testDebugUnitTest; CI runs that too (one fork there, so nothing to balance).
class UnitShardExclude(
    private val index: Int,
    private val count: Int,
    private val placed: Map<String, Int>,
) : Spec<FileTreeElement> {
    // True for a class file another shard runs. Directories always pass, or Gradle would not walk into them.
    override fun isSatisfiedBy(element: FileTreeElement): Boolean {
        if (element.isDirectory || !element.name.endsWith(".class")) return false
        val cls =
            element.relativePath.pathString
                .removeSuffix(".class")
                .substringBefore('$')
                .replace('/', '.')
        return (placed[cls] ?: Math.floorMod(cls.hashCode(), count)) != index
    }
}

val unitTestTimings = layout.projectDirectory.file("unit-test-timings.tsv")
val unitShardOf: Map<String, Int> =
    run {
        val timed =
            providers
                .fileContents(unitTestTimings)
                .asText
                .orElse("")
                .get()
                .lineSequence()
                .map(String::trim)
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .map { line ->
                    val (seconds, cls) = line.split('\t', limit = 2)
                    cls to seconds.toDouble()
                }.sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })
        val loads = DoubleArray(unitTestForks)
        timed.associate { (cls, seconds) ->
            val lightest = loads.indices.minBy { loads[it] }
            loads[lightest] += seconds
            cls to lightest
        }
    }
val unitTestShards =
    (0 until unitTestForks).map { i ->
        tasks.register<Test>("unitTestShard$i") {
            description = "Shard $i of $unitTestForks of the JVM unit suite, balanced by app/unit-test-timings.tsv (`unitTests`)."
            group = "verification"
            // AGP registers the unit-test task once the variants exist; this action runs later, when the shard is
            // realized, and copies what `testOptions.unitTests.all` gave it.
            val base = tasks.named<Test>("testDebugUnitTest").get()
            testClassesDirs = base.testClassesDirs
            classpath = base.classpath
            javaLauncher.set(base.javaLauncher)
            jvmArgs(base.jvmArgs)
            maxHeapSize = base.maxHeapSize
            forkEvery = base.forkEvery
            maxParallelForks = 1
            systemProperties(base.systemProperties)
            // The inputs and the boards variable testOptions gives testDebugUnitTest, for the same reasons.
            base.environment["KNIT_LAB_BOARDS"]?.let {
                environment("KNIT_LAB_BOARDS", it)
                inputs.property("knitLabBoards", true)
            }
            inputs.property("knitWriteVectors", providers.environmentVariable("KNIT_WRITE_VECTORS").orElse(""))
            inputs
                .dir(rootProject.layout.projectDirectory.dir("vectors"))
                .withPropertyName("wireVectors")
                .withPathSensitivity(PathSensitivity.RELATIVE)
            useJUnit()
            filter {
                base.filter.includePatterns.forEach(::includeTestsMatching)
                base.filter.excludePatterns.forEach(::excludeTestsMatching)
            }
            exclude(UnitShardExclude(i, unitTestForks, unitShardOf))
        }
    }
tasks.register("unitTests") {
    description = "The whole JVM unit suite in $unitTestForks shards balanced by duration (app/unit-test-timings.tsv)."
    group = "verification"
    dependsOn(unitTestShards)
}

// `room3`, not `room`: the Room 3 Gradle plugin (id "androidx.room3") registers its extension under that
// name. Same DSL, same output layout.
room3 {
    // Export the Room schema JSON via the Room Gradle plugin (replaces the raw ksp `room.schemaLocation`
    // arg — the plugin rejects that arg if also set). With only build types (no product flavors) it writes
    // the flat schemas/app.getknit.knit.data.KnitDatabase/<version>.json — same layout the ksp arg produced —
    // which the debug sourceSet below serves as a unit-test asset so MigrationTestHelper can read it.
    // Requires exportSchema = true on KnitDatabase; regenerate the checked-in schema by clearing app/schemas/
    // and rebuilding after any @Database version bump (KSP incremental caching can otherwise skip re-export).
    schemaDirectory("$projectDir/schemas")
}

// Room's generated schema check is one method per this many statements (Room's default is 300). A JVM method is capped at
// 64 KB, and at 300 the second method crossed it once the session set's schema reached 58 tables (`held_receipts`, the
// session-set contract revision 177): "Method too large: onValidateSchema2". Smaller chunks only add methods.
ksp {
    arg("room.validationSplitSize", "200")
}

kotlin {
    compilerOptions {
        // Kotlin warnings are build errors. They are otherwise invisible in day-to-day work: kotlinc only
        // prints a diagnostic for the files it actually compiles, so an UP-TO-DATE / FROM-CACHE / incremental
        // `assembleDebug` reports nothing, and the whole module's warning set only reappears on a cold compile
        // of a variant nobody builds often (which is how eight of them reached 2.5.0 unseen). Nothing else
        // catches these: Android Lint runs its own UAST issue registry, and detekt reports its own rules, not the
        // compiler's, so neither sees an unused expression, an always-true condition, or a missing opt-in.
        //
        // Applies to every compilation in the module — main, unit-test and androidTest — deliberately: a
        // flag that covered only main sources would let the test sources rot instead.
        //
        // `-Pknit.warningsAsErrors=false` turns it back into warnings. That is the escape hatch for a
        // toolchain bump on this deliberately bleeding-edge stack (a new Kotlin, AGP or androidx release can
        // deprecate an API we call and turn a green build red): flip it off, triage, fix, flip it back — do
        // not delete this block. It changes no bytecode, so the release APK stays byte-identical either way.
        allWarningsAsErrors.set(
            providers.gradleProperty("knit.warningsAsErrors").map(String::toBoolean).orElse(true),
        )
    }
}

kover {
    // The coverage agent rides only a run that asks for coverage: a Kover task on the command line (the coverage CI job's
    // koverXmlReportDebug and friends) or `-Pknit.coverage=true`. Applied, Kover attaches it to every test JVM of every run;
    // it cost a plain run ~12% of its class time (~20% on the CPU-bound classes, 2026-12-04), and its probes hold memory
    // in each fork. The requested tasks are part of the configuration cache's key, so a coverage run is configured anew.
    val coverage =
        providers.gradleProperty("knit.coverage").map(String::toBoolean).getOrElse(false) ||
            gradle.startParameter.taskNames.any { it.substringAfterLast(':').startsWith("kover", ignoreCase = true) }
    currentProject {
        instrumentation {
            disabledForAll.set(!coverage)
        }
    }
    // Coverage is measured from the DEBUG unit tests (`:app:testDebugUnitTest` — the JVM mesh/protocol/data +
    // Robolectric Room/Compose suites), so the per-variant report tasks to run are the *Debug ones:
    //   ./gradlew :app:koverHtmlReportDebug   → app/build/reports/kover/htmlDebug/index.html
    //   ./gradlew :app:koverXmlReportDebug    → app/build/reports/kover/reportDebug.xml (CI-parseable)
    reports {
        filters {
            excludes {
                // Generated code, and the code no release build ships — everything else hand-written
                // (including di/ wiring and the Robolectric-tested *ScreenContent composables) stays measured
                // so the number is honest about what users run.
                // NOTE: in Kover class globs, `*` does NOT cross the package separator `.` — use `**` to
                // span packages (verified on-report; a bare `*_Impl` matches nothing here). `$$serializer`,
                // `R`, and `Manifest` never appear in the report, so they need no rule.
                classes(
                    "**_Impl", // Room-generated DAO/database implementations (KSP)
                    "**_Impl$*", // ...and their nested classes ($1, $Companion, open-delegates)
                    "**ComposableSingletons*", // Compose-generated lambda-holder classes
                    "**BuildConfig", // generated BuildConfig
                    // The debug source set (src/debug/java) outside the two packages below — the release
                    // twin of DemoWiring is a no-op stub, and the report is the debug variant's.
                    "app.getknit.knit.di.DemoWiring*",
                    "app.getknit.knit.di.CallWiring*", // voice calls: not in a shipped artifact (`calls` up top)
                    "app.getknit.knit.mesh.DemoTransport*",
                    "app.getknit.knit.mesh.DemoLoraPlane*",
                    "app.getknit.knit.mesh.DemoBoardDirectory*", // declared in DemoLoraPlane.kt
                )
                // The debug bridge and the demo seeder/director (src/debug/java), plus main's DemoComposer —
                // inert unless the debug director emits, and stripped by R8 from release.
                // The call surfaces (`ui/call`) are the same: built only where `BuildConfig.CALLS` is on.
                packages("app.getknit.knit.debug", "app.getknit.knit.demo", "app.getknit.knit.ui.call")
            }
        }
    }
}

detekt {
    // Overlay config/detekt/detekt.yml on detekt's bundled defaults (== the old CLI's --build-upon-default-config).
    // Every detekt task reads these, the type-resolved variant tasks below included. Reports land in build/reports/detekt/.
    buildUponDefaultConfig = true
    config.setFrom(files("$rootDir/config/detekt/detekt.yml"))
    // The loops BarePeriodicLoop found when it arrived (#207); fix one rather than add to it.
    baseline = file("$rootDir/config/detekt/baseline.xml")
}

dependencies {
    // Knit's own rules (ruleset `knit`): BarePeriodicLoop, #206. Loaded into every detekt task of this module.
    detektPlugins(project(":detekt-rules"))
}

// detekt runs WITH type resolution over every Kotlin source folder the app has, and only that way (ADR 2026-11.acs5).
// The plugin's plain `detekt` task has no compile classpath, so it silently skips every rule that needs types
// (LongParameterList and UnusedImport among them in detekt 2.0), and it reads only the sources it is handed. It is
// switched off below and stands for `detektAll`, so `./gradlew detekt`, `check` and anything else that names it run
// this. The variant tasks come from the plugin, each against its compilation's classpath and reusing the extension's
// config, baseline and rules; each depends on that compilation's compile task, so this compiles the debug app and its
// three test kinds. .agents/context/toolchain.md, "Static analysis".
//   detektDebug               src/main + src/debug
//   detektDebugUnitTest       src/test + src/testDebug
//   detektDebugAndroidTest    src/androidTest
//   detektDebugScreenshotTest src/screenshotTest
//   detektReleaseStubs        src/release (below)
// src/calls, src/liveCalls and src/stt hold only manifests and keep rules; src/faceRedaction only assets; src/peerUpdate
// and src/stickerPacks only manifests.
//
// src/release holds the no-op demo/keystore stubs that release, staging and nonMinifiedRelease compile in place of
// src/debug's. detektRelease would compile all of release and read src/main a second time for them, so these two
// files are read against debug's classpath instead: every type they name is src/main's, there too, and debug's
// same-named stubs on that classpath only shadow them, which no rule reads. The classpath is the debug compile's own,
// as the plugin wires detektDebug's: taken from detektDebug, it would make this wait on that task's analysis and be
// skipped whenever detektDebug finds something and the run has no --continue.
val detektReleaseStubs =
    tasks.register<dev.detekt.gradle.Detekt>("detektReleaseStubs") {
        group = "verification"
        description = "Run detekt with type resolution on src/release, against the debug classpath"
        val compile = tasks.named<org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile>("compileDebugKotlin")
        setSource(files("src/release/java"))
        classpath.from(compile.flatMap { it.destinationDirectory }, compile.map { it.libraries })
        friendPaths.from(compile.flatMap { it.destinationDirectory }, compile.map { it.friendPaths })
        jvmTarget.convention(compile.flatMap { it.compilerOptions.jvmTarget.map { target -> target.target } })
        languageVersion.convention(compile.flatMap { it.compilerOptions.languageVersion.map { version -> version.version } })
        apiVersion.convention(compile.flatMap { it.compilerOptions.apiVersion.map { version -> version.version } })
        optIn.convention(compile.flatMap { it.compilerOptions.optIn })
        freeCompilerArgs.convention(compile.flatMap { it.compilerOptions.freeCompilerArgs })
    }

val detektAll =
    tasks.register("detektAll") {
        group = "verification"
        description = "Run detekt with type resolution on every Kotlin source folder of :app"
        dependsOn("detektDebug", "detektDebugUnitTest", "detektDebugAndroidTest", "detektDebugScreenshotTest", detektReleaseStubs)
    }

// The plain task is the type-resolved sweep by another name: it analyses nothing itself, and its dependency runs
// detektAll for whoever asks for `detekt`.
tasks.named("detekt") {
    enabled = false
    dependsOn(detektAll)
}

ktlint {
    // Pin the ktlint *tool* version (libs.versions.ktlint) so rule behavior stays fixed independent of the
    // plugin version. Rules come from the repo-root .editorconfig (auto-discovered), incl. the @Composable
    // function-naming opt-out. `ktlintFormat` autocorrects; `ktlintCheck` verifies. Reports → build/reports/ktlint/.
    version.set(libs.versions.ktlint.get())
    reporters {
        reporter(ReporterType.PLAIN)
        reporter(ReporterType.HTML)
        reporter(ReporterType.SARIF)
    }
}

dependencyLocking {
    // Lock resolved versions to app/gradle.lockfile so Trivy (and reproducible builds) have a concrete
    // dependency manifest to scan — there is no other lockfile/SBOM. Native Gradle, no plugin. Regenerate
    // with `./gradlew :app:dependencies --write-locks` after bumping versions in libs.versions.toml.
    lockAllConfigurations()
}

// A release-shaped build whose runtime differs from the default's (`-PliveCalls=false`, `-PmeshCalls=false`,
// `-Pstt=false`, `-Ptranslate=false`, `-Pslim=true`) is a maintainer's or the slim APK: it drops WebRTC, core-telecom,
// Moonshine or translate-native from the runtime classpaths the lock state records, so those go unlocked rather than lock
// a second runtime. The slim APK only removes libraries, and `gradle/verification-metadata.xml` still pins the bytes of
// everything it resolves. `-Ptranslate=false` drops translate-native from every build type's, debug's included, so it
// unlocks those too. The versions still come from the catalog; a -P-free build is never affected. Regenerate the
// lockfile with no such flag set, `~/.gradle/gradle.properties` included.
if (!liveCallsInRelease || !meshCallsInRelease || !sttInRelease || !translate) {
    configurations.configureEach {
        if (name.endsWith("RuntimeClasspath") && (!translate || !name.startsWith("debug"))) {
            resolutionStrategy.deactivateDependencyLocking()
        }
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    // Lifts the transitive navigationevent to 1.2.0 (catalog comment: Play crash on API 34 back gestures).
    implementation(libs.androidx.navigationevent)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.exifinterface)
    // Short videos (data/video/): Transformer re-encodes, Effect scales and drops frames, and Muxer writes the
    // MP4 into memory so no plaintext video ever reaches the filesystem.
    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.media3.effect)
    implementation(libs.androidx.media3.muxer)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    // ProcessLifecycleOwner, for AppVisibility (#170). Already shipped transitively and initialised by androidx.startup.
    implementation(libs.androidx.lifecycle.process)

    // Coroutines
    implementation(libs.kotlinx.coroutines.android)

    // Serialization (wire protocol: CBOR for compact mesh frames; JSON for the file-header sidecar)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.serialization.cbor)

    // Persistence
    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.sqlcipher.android) // at-rest encryption for the Room DB (SQLCipher)

    // Dependency injection (Koin — pure-Kotlin, no Gradle plugin / no AGP coupling)
    implementation(libs.koin.android)
    implementation(libs.koin.androidx.compose)

    // Mesh transport is Wi-Fi Aware (android.net.wifi.aware.*, framework API) — no external dependency.

    // Images
    implementation(libs.coil.compose)
    implementation(libs.coil.gif) // animated GIF/WebP decoding (keyboard GIFs)

    // On-device ML runtimes (no network; models bundled in assets). See the version catalog for why
    // the bare classic interpreter (LiteRT 1.4.x) is used rather than MediaPipe or the heavier LiteRT 2.x.
    // The text toxicity tokenizer is pure Kotlin (SentencePieceTokenizer, parses tokenizer.json via
    // kotlinx-serialization) — no native tokenizer lib, so nothing to 16 KB-align and no .so added to the APK.
    implementation(libs.litert)

    // E2E encryption (Tink — Java + native, no Kotlin metadata / no Gradle plugin, like SQLCipher)
    implementation(libs.tink.android)
    // Post-quantum ML-KEM-1024 / ML-DSA-87 (mesh/crypto/pq/, ADR 2026-11.d97g): BouncyCastle's lightweight API,
    // pure Java, never registered as a provider.
    implementation(libs.bouncycastle.bcprov)
    // QR identity verification (safety-number / QR verify screen). zxing core is the pure-Java codec for
    // both directions — it renders our identity QR (ui/image/QrCode.kt) and decodes camera frames
    // (ui/scan/QrDecoder.kt). CameraX drives the camera; we own the analyze loop so a malformed frame can
    // never throw off the main thread. See ADR 015 and the cameraX pin in the version catalog for why
    // zxing-android-embedded was dropped.
    implementation(libs.zxing.core)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    // Offline "Share Knit app": when installed from Play as an App Bundle, merge the on-device split
    // APKs into one universal APK (ARSCLib) and re-sign it (apksig). Both pure Java, no Kotlin metadata —
    // see gradle/libs.versions.toml. Used only by ui/invite/ApkMerger.kt.
    implementation(libs.reandroid.arsclib)
    implementation(libs.apksig)

    // The spool (Internet-relay) plane's WebSocket client, the link-preview fetch and the ticket key swap — see
    // docs/SPOOL_PROTOCOL.md, ADRs 2026-09.n752 and 2026-10.3sk7 and the version catalog. The mesh itself never
    // touches it: only mesh/spool/OkHttpSpoolDialer.kt, linkpreview/OkHttpPreviewFetcher.kt and
    // mesh/spool/OkHttpTicketIssuer.kt may import okhttp3, and all three are off unless the user turns them on.
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.koin.test.junit4)
    testImplementation(libs.mockk) // relaxed mocks of the concrete Room-backed repos in InboundPipelineTest
    testImplementation(libs.okhttp.mockwebserver) // a socket for OkHttpPreviewFetcherTest and OkHttpTicketIssuerTest
    // JVM Room/DAO + migration tests (finding #5): Robolectric supplies a Context + framework SQLite so
    // in-memory Room runs the real eviction/GC SQL, and room-testing's MigrationTestHelper rebuilds the
    // exported schema on that same shadowed SQLite (via androidx.sqlite's AndroidSQLiteDriver, already pulled
    // by Room). See app/src/test/java/app/getknit/knit/data/.
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.junit) // AndroidJUnit4 runner on the JVM (delegated by Robolectric)
    testImplementation(libs.androidx.test.core) // ApplicationProvider.getApplicationContext()
    testImplementation(libs.androidx.room.testing) // MigrationTestHelper (was androidTest-only)
    // Compose UI tests run on Robolectric (createComposeRule in :app:testDebugUnitTest, no emulator) against
    // the stateless *ScreenContent composables. The BOM (implementation platform) and compose-ui-test-manifest
    // (debugImplementation, below) are already on the unit-test classpath; only the junit4 rule needs adding.
    testImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    // Accessibility Test Framework (ATF) checks in the Compose suite — the same framework the Play
    // pre-launch report runs. Pulls ATF + AccessibilityValidator transitively; drives the API-34+
    // a11y package (app.getknit.knit.a11y, @RequiresApi(34)). See .agents/context/testing.md.
    androidTestImplementation(libs.androidx.compose.ui.test.junit4.accessibility)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.room.testing)
    // Firebase Test Lab seeded UI suite (app/src/androidTest/…/ui): explicit runner + rules
    // (ActivityScenario/GrantPermissionRule; runner was only transitive) and the Orchestrator + its
    // test-services APK (androidTestUtil, for local connectedDebugAndroidTest parity). See AGENTS.md /
    // .agents/context/testing.md.
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.services.storage) // TestStorage: FTL-collected screenshots
    // UIAutomator black-box suite (app.getknit.knit.uiauto): drives the real app process via resource-ids
    // (testTagsAsResourceId) + the system UI (notification shade, Recents). See .agents/context/testing.md.
    androidTestImplementation(libs.androidx.test.uiautomator)
    androidTestUtil(libs.androidx.test.orchestrator)
    androidTestUtil(libs.androidx.test.services)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
    // Experimental voice calls' media (docs/VOICE_CALLS.md) and the Telecom integration that owns a call's audio route
    // (§3.13): compiled against everywhere, packaged only where `liveCalls` (WebRTC) or either call kind (core-telecom)
    // is on (see the flags up top). Debug carries them whatever the flags say, so its lock state never moves.
    compileOnly(libs.webrtc.android)
    compileOnly(libs.androidx.core.telecom)
    debugImplementation(libs.webrtc.android)
    debugImplementation(libs.androidx.core.telecom)
    // The speech runtime of transcripts and captions (docs/VOICE_CALLS.md C-3.11-9), packaged only where `stt` is on. Not
    // transitive: its appcompat/material/okhttp/WorkManager serve wrappers we never call (libs.versions.toml).
    compileOnly(libs.moonshine.voice) { isTransitive = false }
    debugImplementation(libs.moonshine.voice) { isTransitive = false }
    // The translation runtime (ADR 2026-10.t2h6): compiled against everywhere, packaged in every build type unless
    // `-Ptranslate=false` or the slim preset. Its keep rule travels in the AAR.
    compileOnly(libs.translate.native)
    if (translate) runtimeOnly(libs.translate.native)
    android.buildTypes.names.filter { it != "debug" }.forEach { buildType ->
        if (liveCallsInRelease) add("${buildType}RuntimeOnly", libs.webrtc.android)
        if (callsInRelease) add("${buildType}RuntimeOnly", libs.androidx.core.telecom)
        if (sttInRelease) {
            addProvider<MinimalExternalModuleDependency, ExternalModuleDependency>("${buildType}RuntimeOnly", libs.moonshine.voice) {
                isTransitive = false
            }
        }
    }
    // Compose Preview Screenshot Testing: `@PreviewTest` plus the preview renderer's tooling, for the
    // `screenshotTest` source set only. See .agents/context/testing.md.
    screenshotTestImplementation(libs.compose.screenshot.validation.api)
    screenshotTestImplementation(libs.androidx.compose.ui.tooling)
}

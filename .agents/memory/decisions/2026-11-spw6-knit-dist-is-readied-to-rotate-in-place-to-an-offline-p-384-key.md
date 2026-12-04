---
id: "2026-11.spw6"
slug: knit-dist-is-readied-to-rotate-in-place-to-an-offline-p-384-key
title: "knit-dist rotates in place to an offline P-384 key, API 33 and later first"
date: 2026-11-30
topics: [release, fdroid, security, signing, transfer, post-quantum]
---

# ADR 2026-11.spw6 — knit-dist rotates in place to an offline P-384 key, API 33 and later first

Status: Proposed (2026-11-30, amended 2026-12-04: rotate now, in two steps; the amendment at the end). Discussion:
getknit/knit#67. A recommendation for the maintainer to accept, amend or reject. No key, signing config, workflow or
fdroiddata file changed with this record. It would supersede `context/distribution.md`'s "treat it as permanent".
ADR 014's one-way door is a different claim: it concerns moving to F-Droid's own key, and it still holds, since no
lineage runs from `knit-dist` to F-Droid's key.

**Why now.** A rumour says a frontier AI lab has factored RSA-2048. On 2026-11-30 it is unverified: nothing is
published, and Germany's BSI is reviewing it. True or not, it exposed that one RSA key guards every off-Play install.
`knit-dist.jks` holds that key. Its certificate is SHA-256
`b18a283d11797c2a84a008c1fcb9e1b864e7b4c3b301408f7a4a80624b0e631c`, RSA 2048, and the v2.13.0 full and slim APKs carry
it in a v2 signature only, with no v3 block and no lineage. `.fdroid.yml` pins it in `AllowedAPKSigningKeys`. Peer
updates (ADR 2026-11.29m7) make a forged `knit-dist` key worse than a forged download: a forged build installs on a
contact's phone after one tap and can then pass from contact to contact. The rest of Knit's crypto (X25519, Ed25519,
P-256) is out of scope.

**What changed by 2026-12-04.** RSA-2048 is still not publicly factored. NSA's advisory PP-26-4956, "Immediate Actions
to Push Toward Post-Quantum" (December 2026), tells national-security systems to "Re-sign software, firmware, and update
packages using the new algorithms". Its inventory step flags "elliptic curves other than P-384 or P-521 for ECDH or
ECDSA, EdDSA", and it allows CNSA 1.0 (ECDSA on P-384, RSA of 3072 bits or more) as the interim. Its CNSA 2.0 table
names ML-DSA-87, or LMS and XMSS, for signing software. A joint ONCD, NSA and CISA statement the same week says the
discoveries AI companies disclosed "do not present an immediate and widespread threat". Anthropic's lattice papers
(2026-11-30) give an asymptotic quantum attack on module lattices, which reviewers judge impractical against the ML-KEM
and ML-DSA parameter sets. None of this meets T1 as written. On 2026-12-04 the maintainer asked for a plan to rotate now instead.

**The claim it overturns.** `distribution.md` and `keystore.properties.example` say rotating `knit-dist` forces every
off-Play user to reinstall. Android does not force that. F-Droid's tooling does, today.

## What was checked, and how

All of the checks below were run on 2026-11-30, except the three sections dated 2026-12-04, with throwaway keys only: RSA-2048 standing in for `knit-dist`, a
P-256 successor, a P-384 key and an attacker's RSA-2048 key. They used a manifest-only APK
(`app.getknit.rotationtrial`, minSdk 29, targetSdk 36), build-tools 37.0.0's apksigner, and read-only Knit_API29
(API 29) and Knit_A11y_API34 (API 34) emulators. Sources were read at their current heads: apksig `main` 184702d,
fdroidserver `master` fa7b54e, fdroidclient d2cf05b, androguard 4.1.4, apksigcopier 1.1.1 and AOSP
`frameworks/base` `main`.

### A v2-only app rotates in place on API 28 and later

- **The platform's rule.** `PackageManagerServiceUtils.verifySignatures` accepts an update when the new APK's lineage
  grants `INSTALLED_DATA` to the installed signer, or when the installed lineage grants `ROLLBACK` to the new signer.
  The installed app needs no v3 block of its own.
- **Tested.** A v2-only build signed with the old key installed. A later build carrying a v3.0 block, signed by the
  new key with an old → new lineage, then installed over it on API 29 and on API 34, and its signer became the new
  key.
- **The flags.** The lineage needs the old key once:

  ```sh
  apksigner rotate --out knit-dist.lineage \
    --old-signer --ks knit-dist.jks --ks-key-alias knit-dist \
    --new-signer --ks <new key>
  ```

  Each release is then signed with the new key alone:

  ```sh
  apksigner sign --ks <new key> --lineage knit-dist.lineage --rotation-min-sdk-version 28 \
    --v1-signing-enabled false --v2-signing-enabled false --v3-signing-enabled true <apk>
  ```

  With v2 left on, apksigner signs the v2 block with the oldest key in the lineage (its `--lineage` help). Every release
  would then need the old key, and F-Droid would refuse the APK (see the F-Droid findings). minSdk 29 needs no v2 block,
  since API 28 and later verify v3. A build signed by the new key and the lineage alone verified on API 29 to 33 and
  installed over a rotated build on both emulators.
- **`--rotation-min-sdk-version` (belief confirmed).** apksig's `DEFAULT_ROTATION_MIN_SDK_VERSION` is 33
  (`V3SchemeConstants`). By default apksigner writes a v3.0 block signed by the old key for API 24 to 32 and a v3.1
  block signed by the new key for API 33 and later. `apksigner verify --min-sdk-version N --max-sdk-version N`
  reported the old certificate at 29 and 32 and the new one at 33. The API 29 emulator then accepted an old-key-only
  update after that "rotation". Any value of 32 or less becomes a plain v3.0 rotation for API 28 and later
  (`ApkSigner.Builder.setMinSdkVersionForRotation`). Knit must pass 28 (or 29) explicitly.

### A rotated phone refuses the old key, and a phone that never updates does not

- **Rollback is off by default.** apksig grants installed-data, permission, shared-UID and auth to a past signer by
  default, never rollback (`SigningCertificateLineage.calculateDefaultFlags`). `apksigner lineage --print-certs` on the
  test lineage shows "Has rollback capability: false". `--set-rollback` must never be passed: apksigner's own help
  says it "effectively removes any benefit of signing certificate rotation".
- **Tested on both emulators after the rotation.** A higher versionCode signed only by the old key was refused with
  `INSTALL_FAILED_UPDATE_INCOMPATIBLE`. So was a build an attacker made with a forked lineage (old → attacker key).
- **Phones that never install the rotated build stay exposed.** A phone that never installed the rotated build accepted
  the forked-lineage build on API 29 and API 34. Whoever holds or factors the old key can update such a phone, by
  signing directly or through a lineage of their own. Rotation protects only the phones that update before that
  happens, and it never reaches the rest.

### F-Droid: the metadata takes two keys, the server reads the wrong certificate, and the client refuses

- **`AllowedAPKSigningKeys` takes a list.** It is `TYPE_LIST` in `metadata.py`. `fdroid build` checks
  `used_key not in expected_keys` (`build.py:1278-1298`), and `fdroid update` checks every indexed signer against the
  list (`update.py:2785-2796`).
- **fdroidserver sees one certificate.** `common.get_first_signer_certificate` reads the v3.0 block's certificate and
  the v2 block's (`get_certificates_der_v3`, `get_certificates_der_v2`). It never reads v3.1, although androguard
  4.1.4 can, and it returns nothing when they differ ("APK signatures have different certificates"). Run through the
  installed fdroidserver 2.4.6, which has the same logic:

  | Rotation | What F-Droid records |
  | --- | --- |
  | none (today) | old certificate |
  | apksigner default (v3.1 at API 33) | old certificate: it reads the v3.0 and v2 blocks |
  | v3.0 at API 28, v2 on | nothing, so `fdroid update` raises "Failed to get APK signing key fingerprint" (`update.py:1963`) |
  | v3.0 at API 28, v2 off | new certificate |

  `fdroid build` only warns ("reference binary missing signature") when it gets nothing, so the failure surfaces at
  index time.
- **The client compares the oldest certificate with the index.** `UpdateChecker.getUpdate` compares
  `packageInfo.signatures` with the version's indexed signer. For an app with a lineage, the platform answers
  `GET_SIGNATURES` with the oldest certificate (`PackageInfoUtils`: "Return the oldest cert so that programmatic checks
  keep working"). The client's own comment reads "always gives us the oldest signer, even if they rotated certs by
  now". A version indexed under the new certificate is therefore never offered as an update to any existing install,
  rotated or not. Fresh installs work. fdroidclient#3303, "APK signing key rotation support", is open: a maintainer's
  test showed the client refusing rotated-key updates. That maintainer's test repo indexes its v3.1-rotated APK under
  the old certificate and its rotated-key APK under the new one, which matches the table above.
- **apksigcopier does not need a change, but `apksigner` does.** apksigcopier copies the APK Signing Block as opaque
  bytes (`extract_v2_sig`), so the lineage and any v3.1 block survive. `compare` then runs `apksigner verify`
  (`do_compare`). This was read in the source, not run: the session was not allowed to execute downloaded code.
  fdroidserver#1342 says the same about the graft. The `apksigner` that verifies decides the outcome. Debian's
  31.0.2 package verified the v3.0-rotated APK but rejected the v3.1-rotated one ("Target SDK version 36 requires a
  minimum of signature scheme v2"), because it cannot see the v3.1 signer covering API 33 and later. fdroidserver uses
  the newest build-tools from 30.0.0, but never 33.x, which it calls broken for v3 (`find_apksigner`).
- **Upstream status.** F-Droid's own tracker records the same gaps: fdroidserver#1296 (key-rotation support for the
  index signer and `AllowedAPKSigningKeys`), #1342 (v3.1 in signature copying) and #1254 (rotation for reproducible
  builds) are open and marked help-wanted. fdroidserver!1863 (open, idle since 2026-09-27) indexes a rotated APK
  under its whole lineage, oldest first, which the current client already matches. It reads the lineage only from
  a v3.1 block, though. Run at 00e879d, it indexed a v3.0 rotation (`--rotation-min-sdk-version` 28) as the new key
  alone. Its own walk, pointed at the v3.0 signed data, gives old then new. The maintainer reported that gap on
  !1863 and Knit's need on #1296 (2026-11-30).

### apksigner's default rotation passes the buildserver and rotates an API 34 phone (2026-12-04)

- **The buildserver's apksigner.** The local copy of `registry.gitlab.com/fdroid/fdroidserver:buildserver`, built
  about six weeks earlier, ships Debian's apksigner 35.0.2. It verified the v3.1-rotated trial APK (old key for API
  24–32, new for 33 and later), so the Debian 31.0.2 failure above does not apply there. Which apksigner F-Droid's
  `fdroid publish` runs is still unknown.
- **Tested on the API 34 emulator**, with an RSA-2048 old key and a P-384 new one. A default-rotation build (v2 and
  v3.0 by the old key, v3.1 by the new key with the lineage) installed over an old-key build, and the signer became the
  new key. Afterwards the phone refused an old-key-only build and a forked lineage. It took a later v3.1 build, and a
  plain v3.0 build signed by the new key with the lineage, which is the shape step 2 below ships. fdroidserver records
  the old certificate for the v3.1 build, as the table above says.

### A decoy signer keeps F-Droid's index on the old key (2026-12-04)

- **The idea.** fdroidserver records `certs_v3[0]`, the first certificate of the first v3.0 signer
  (`get_first_signer_certificate`, `common.py:3552-3558`), and a v3 block may hold several signers with separate SDK
  ranges. The first signer is the old key for API 28 alone, a range no install can have at minSdk 29. The second is
  the new key with the lineage, for API 29 and later. F-Droid then indexes the old certificate while every phone
  verifies the new one.
- **How it was built.** apksigner cannot write it: `--next-signer` gives an older signer only the versions where the
  newest key's algorithm is unsupported, and `SignerConfig.setMinSdkVersion` serves v3.1 targeting. A 60-line program
  on apksig's `V3SchemeSigner` wrote it (`/media/walter/data/knit-dist-rotation-trial/decoy-2026-12-04/`).
- **Tested.** fdroidserver 2.4.6 and master `cdfdce83` record the old certificate, so `AllowedAPKSigningKeys` needs no
  change. apksigner 37.0.0, Debian's 31.0.2 and the buildserver's 35.0.2 all verify it as v3.0, new signer, lineage
  old → new, rollback off. On the API 29 and API 34 emulators it installed over an old-key build, and the signer
  became the new key. Afterwards both phones refused an old-key-only build and a forked lineage, and took a plain v3.0
  build.
- **Why it is held.** It rotates every phone through every channel with nothing changed at F-Droid. But it works by
  giving fdroidserver's reader a signer no phone uses, and that function's docstring says it errors out when there are
  more certificates. It ships only with F-Droid's explicit agreement, which the maintainer doubts it will get. It also
  needs the old key for every release. Not run: the F-Droid client end to end, `fdroid build`'s `apksigcopier
  compare`, and a real Knit APK through the program.

### The v3.2 hybrid signer did not sign (2026-12-04)

apksigner 37.0.0's `--hybrid-signer-role classical|pqc`, given an ML-DSA-87 key and certificate made with OpenSSL
3.5.6, threw a `NullPointerException` in its lineage checks on every combination tried. Without `--signer-lineage` the
classical signer's lineage was null. With it on a rotated classical signer, the PQC signer's lineage was null. How v3.2
combines with a lineage, and what fdroidserver and the F-Droid client make of a v3.2 block, are untested.

### Peer updates across the rotation

- **What the code does now.** `AndroidAppUpdate.read` pins `pinOf(signers.min())`, and `currentSigners` keeps only
  the newest certificate of the lineage. `UpdateEligibility.worthAsking` requires equal pins. `archiveRefusal` checks
  that the archive's whole lineage (`provenSigners`) contains the installed build's current signer.
- **An old-key phone and a newer rotated contact.** The pins differ (old against new), so no hint shows and the
  old-key phone never asks, although the archive check and the platform would both accept the build. This is the gap
  that matters: a peer update from a contact is the way an offline phone would reach the rotated build. The fix is to
  pin the lineage root (`signingCertificateHistory.first()`). Before the rotation the root is the newest certificate,
  so the 8 wire bytes keep their meaning in every build. The fix has to ship in the rotated build at the latest.
  Landing it before the first release that ships peer updates is cleaner: they are dark in v2.13.0 and on by default
  on main since 798b155dd.
- **A rotated phone and an old-key build.** An older build is never asked for. A forged build with a higher
  versionCode can announce any pin it likes, since the pin is the sender's claim. It fails `archiveRefusal` ("another
  signer": `{old}` does not contain `{new}`), and the platform refuses it as well. A forked lineage (old → attacker)
  fails both the same way. Rotated to rotated and old to old are unchanged.
- **The cost of the default v3.1 rotation.** Under it, an API 29–32 phone and an API 33+ phone running the same build
  report different current signers, so with newest-certificate pins they could never update each other. Root pins
  avoid that too.
- **`release.yml` breaks at the first rotated release.** Its signing check reads the first `certificate SHA-256 digest`
  line of `apksigner verify --print-certs`. Today that is the V2 signer. For both rotated shapes it is the new
  certificate (the V3.1 or V3.0 signer), so the first rotated release fails against the old pin. That is correct until
  the check is rewritten. Three readers take `AllowedAPKSigningKeys` as a one-line scalar and would break on a list:
  `release.yml`'s preflight (lines 215-217), the signing check (`sed`, line 338) and the release body (line 581). So
  would `.private`'s `preflight-tag.py:122`.

### Every place the fingerprint lives

- `.fdroid.yml:190` and fdroiddata's `metadata/app.getknit.knit.yml` (`AllowedAPKSigningKeys`).
- `.github/workflows/release.yml`: lines 215-217, 338-361, 581 and 635. `.private/.agents/skills/release/scripts/`:
  `preflight-tag.py`, plus `bump.py` and `fdroiddata-mr.sh`, which anchor on the line.
- `https://getknit.app/.well-known/assetlinks.json` (`docs/CONTACT_CARD.md` §6). It is live and lists two
  fingerprints: `A1:FC:…:2B:D5` (Play App Signing) and `B1:8A:…:63:1C` (`knit-dist`). Its source is not in this repo.
  The new fingerprint is added beside the old one, which stays for phones that never update.
- Prose that calls the key permanent: `keystore.properties.example:17-29` and `context/distribution.md` (now pointing
  here). Past Release bodies (`.private/releases/*/gh-release-body.md`) keep it as history.
- The app code holds no pin. Peer updates read signers from the installed package.

### Offline app-share: both texts were half right

`prepareKnitApk` shares the installed APK unchanged when the install is a single APK, which every `knit-dist` install
is: F-Droid, GitHub, sideload and peer update. It merges the splits and re-signs them with the per-install P-256
`ShareSigningKey` only for a Play (split) install. `distribution.md` described the first case, and `ShareSigningKey`'s
KDoc presented the second as every install. The KDoc and `ApkMerger`'s comments also said minSdk 33, which has been
stale since 75a7da667 lowered it to 29. `ApkMerger`'s `SIGN_MIN_SDK = 33` is harmless: a P-256 APK signed with
v2 + v3 at min SDK 33 installed on the API 29 emulator. The comments and `distribution.md` were corrected with this
record. The constant was left alone.

## Options weighed

- **Keep the key permanent (today).** Rejected. The premise is wrong, and a factored key would leave every off-Play
  phone forgeable with no remedy except a reinstall that nobody can authenticate.
- **Rotate now with apksigner's defaults (v3.1 at API 33).** F-Droid keeps indexing the old certificate, so its users
  keep updating. But API 29–32 phones never rotate. The old key must sign every future release (v2 and v3.0), so it
  never leaves the release path. And every `apksigner` in the chain must be 34 or later: the buildserver's is 35.0.2,
  and `fdroid publish`'s is unknown. This protects API 33+ phones only. Proposed as step 1 (2026-12-04): it is the one
  rotation F-Droid carries today with nothing changed on its side.
- **Rotate now with a v3.0 lineage at API 28 and v2 off.** Every phone that updates rotates, and the old key leaves the
  release path. But F-Droid indexes the new certificate, and its client never offers that build to an existing
  install. F-Droid users would stop updating without any error. Proposed as step 2, at T3 or earlier at T1 or T2.
- **A decoy signer for API 28** (the 2026-12-04 finding). Every phone rotates and F-Droid keeps indexing the old key.
  Held: it ships only if F-Droid agrees to it, and then it replaces step 2's layout.
- **Sign each channel differently** (v3.1 for F-Droid's `Binaries:` file, v3.0 for GitHub and peers). Rejected. An
  API 29–32 phone rotated by a GitHub or peer build would then refuse F-Droid's next build, which the F-Droid client
  would still offer, since it matches on the oldest certificate.
- **Prepare everything now, and rotate on a trigger or as soon as F-Droid can carry the rotation.** The 2026-11-30
  recommendation. Superseded on 2026-12-04: waiting starts the rotated population at zero on the day it is needed, and
  F-Droid has been slow to take !1863 and #1296.

## Decision (proposed)

Amended 2026-12-04 (the amendment at the end): the rotation no longer waits for a trigger, and it runs in two steps.

**Readied first.** Each of these can be done and tested without changing what users run. Items 1 to 4 gate step 1:

1. **The successor key.** EC P-384, generated on an offline machine, then written to two hardware tokens (PIV) kept
   in separate places, plus one passphrase-encrypted offline copy. It is never a CI secret.
2. **The lineage.** Built once with `apksigner rotate` using default capabilities, never `--set-rollback`. It is
   public data, but it stays with the key until the cut.
3. **The release path, tested end to end with a throwaway key and lineage.** `assembleRelease` builds unsigned, and
   apksigner signs per step 1's recipe below. AGP 9.5.2's `ApkSigningConfig` has v1–v4 switches but no lineage input.
   The test proves two things: `apksigcopier compare` still matches F-Droid's unsigned rebuild (that is, apksigner's
   alignment equals AGP's outside the signing block); and the signing check compares the v3.1 signer with the new pin,
   and the v3.0 signer, the v2 signer and the lineage root with `b18a283d…` (`apksigner lineage --in <apk>
   --print-certs`), with rollback off. Step 2 adds a third: `release.yml` and `preflight-tag.py` read
   `AllowedAPKSigningKeys` as a list.
4. **Peer updates pin the lineage root**, with an `UpdateEligibilityTest` case for an old/rotated pair and a mesh-lab
   scenario that ends in an `ap` offer from a rotated contact to an old-key phone. Step 1 cannot ship without it: an API
   29–32 phone and an API 33+ phone running the same build report different current signers.
5. **F-Droid.** Ask on #1296 whether F-Droid would accept the decoy layout for step 2, and which apksigner
   `fdroid publish` runs. Follow fdroidserver!1863 until it covers a v3.0 rotation and merges (the gap was reported
   there and on #1296, 2026-11-30). Dry-run `fdroid build` and `fdroid update` on a throwaway-lineage APK of each
   layout in the buildserver image (`distribution.md`'s recipe), noting which apksigner they pick.

**Step 1: the cut, now.** The next stable release once items 1 to 4 are done. It is signed with apksigner's default
rotation: v1 off, v2 and v3.0 by `knit-dist` (API 29–32), and v3.1 by the P-384 key with the lineage (API 33 and
later), rollback off. `--rotation-min-sdk-version` is left at its default of 33:

```sh
apksigner sign --ks knit-dist.jks --ks-key-alias knit-dist --next-signer --ks <new key> \
  --lineage knit-dist.lineage --v1-signing-enabled false <apk>
```

F-Droid indexes it under `b18a283d…`, so `AllowedAPKSigningKeys` and fdroiddata stay as they are, and the F-Droid
client offers it to existing installs. assetlinks gains the new fingerprint. Every phone on API 33 or later that takes
it, from any channel, rotates. A phone on API 29–32 keeps verifying the old key.

**Step 2: every phone.** One stable release, signed with the new key per the v3.0 recipe above (lineage at API 28, v2
off, rollback off). API 29–32 phones rotate, and the old key leaves the release path. `AllowedAPKSigningKeys` becomes
`[b18a283d…, <new>]`. If F-Droid has agreed to the decoy layout by then, step 2 uses it instead, and the list stays a
single pin. Step 2 ships at the **first** of these:

- **T1:** a factorisation of an RSA-2048 modulus the factorer did not generate (the RSA-2048 challenge number, say)
  is published and checked, or BSI, NIST, NCSC or ANSSI says RSA-2048 is practically breakable. A confirmation of
  the current rumour counts.
- **T2:** any sign the `knit-dist` private key is exposed: the keystore or a password leaks, the repo secrets are
  exfiltrated, or an APK signed by `knit-dist` that no tag built turns up.
- **T3:** F-Droid can carry the rotation, meaning fdroidserver indexes such an APK under its lineage (!1863 with
  the v3.0 case) and F-Droid's index is built with that release. Step 2 then needs no threat.

If T1 or T2 comes before T3, and F-Droid has not agreed to the decoy layout, step 2 still ships the same APK to every
channel. The Release notes and the F-Droid listing tell F-Droid users their client will not offer it, and to update
from GitHub or a contact. That holds on API 33 and later too: step 1 has rotated those phones, but the client matches
on the oldest certificate. New F-Droid installs work.

**Custody from step 1.** Until step 2 every release needs both keys, and the new key is never a CI secret, so both keys
sign on the maintainer's machine from step 1: the new key from a token, the old one from `knit-dist.jks`. The four
`KNIT_DIST_*` secrets are deleted once the first rotated release is out. After step 2 no release needs the old key. One
offline copy is kept, used only if the lineage must be rebuilt. Releases and pre-releases are signed by the maintainer.
apksigner reads PKCS #11 keystores (`--ks NONE`, `--provider-class`), which is so far untested with a real token. CI builds and proves the unsigned APK reproducible, and `publish` verifies the uploaded
signature. The cheaper alternative was considered: keep the new key a GitHub secret, but scoped to the `release`
environment, which already requires a reviewer. The four `KNIT_DIST_*` secrets are repo-level today and are read by
`build-signed`, which runs unattended. That alternative keeps a CI-exfiltration path for a key meant to outlive this
one.

## Key type

- **Ed25519 is not available.** apksigner refuses it ("Unsupported key algorithm: EdDSA"). apksig signs RSA PKCS#1 v1.5
  and PSS, ECDSA (SHA-256, or SHA-512 above 256 bits), DSA and, from build-tools 37.0.0, ML-DSA, but the last only in
  the v3.2 hybrid scheme, API 37 and later.
- **EC P-384 (recommended).** It rests on the elliptic-curve discrete log, so a classical factoring advance does not touch
  it. A P-384-signed APK installed on API 29 and API 34. P-384 gives about 192-bit classical strength at negligible
  cost, and it is a curve Knit uses nowhere else. NSA's PP-26-4956 names it, with P-521 and RSA of 3072 bits or more,
  as the interim choice (CNSA 1.0), and lists the other curves and EdDSA for replacement. P-256, acceptable on
  2026-11-30, was dropped on 2026-12-04.
- **RSA-3072 or RSA-4096.** These rest on the same hard problem as the rumour. They buy margin only if the advance is
  in cost or engineering (about 128-bit strength for 3072); an algorithmic advance probably carries over. In RSA's
  favour: it keeps the update channel on a different problem from the elliptic curves Knit's messaging relies on, so a
  classical ECDLP break would not take both at once. The recommendation weighs the live threat (factoring) above that
  hedge.
- **A quantum attack breaks every one of them.** NIST IR 8547 (October 2026, Table 2) deprecates ECDSA, EdDSA and RSA
  at every approved strength after 2030 and disallows them after 2035. The rotation above does not end the work.
  apksigner's v3.2 hybrid signer (P-384 plus ML-DSA-87, API 37 and later) joins the first release after apksigner
  signs it with a lineage and F-Droid's tooling passes it. It failed to sign on 2026-12-04. Phones below API 37 stay
  on P-384.

## What it costs, and what it does not cover

- **Phones that never update stay forgeable** by whoever holds or factors the old key, for as long as they run a
  pre-rotation build. A peer update from such an attacker still needs an accepted contact on a live link, plus Ask and
  Install. Until step 2, every phone on API 29–32 is in that group, updated or not. In T1 or T2 without T3 or the decoy
  layout, F-Droid users on API 29–32 stay in it until they leave the F-Droid client's update path.
- **The old key keeps signing every release until step 2,** so it stays in custody and in the release path.
- **The new key becomes as permanent for rotated phones as the old one was.** A later rotation extends the lineage and
  needs the current key, so losing every copy ends in-place updates for every rotated phone. That is the problem this
  record undoes, so the backups are not optional.
- **The maintainer signs every tag,** alphas included, since a pre-release must install over a stable build
  (`distribution.md`).
- **Play is unaffected.** The Play upload key, whose bundle-derived APK carries RSA-2048 certificate `d7319435…`, can
  be reset through Play Console. The Play App Signing key is Google's.
- **Related, separate (its own ADR to come):** a second check on peer updates, independent of the APK signature. The
  plan is a release signature in SLH-DSA (FIPS 205), not Ed25519. EdDSA is on PP-26-4956's list to replace, and the
  lattice papers narrow ML-DSA's margin on paper; a hash-based signature rests on neither. It is SLH-DSA rather than
  LMS or XMSS, CNSA 2.0's choices for software, because it is stateless. The custody above keeps two tokens and an
  offline copy, and restoring a stateful key from a copy reuses one-time keys. Knit checks it on both ends, so it
  covers every API level and ships through F-Droid with nothing changed there. It protects peer updates only, and
  only on phones running a build that carries the verification key.
- **The rest of Knit's crypto** (X25519, Ed25519, P-256) falls under PP-26-4956's inventory step. Whether that list
  signals a new weakness or restates CNSA 1.0 is unconfirmed. ADR 2026-11.d97g (Proposed) covers it: post-quantum key
  agreement for messages, where the risk is traffic recorded now and decrypted later, and a migratable post-quantum
  identity.

## Guards

None exist yet. They are part of the work to ready step 1: the rewritten `release.yml` signer-and-lineage check, the
root-pin case in `UpdateEligibilityTest`, and the lab scenario named above. At step 1 the check requires the v3.1 signer
to be the new pin, and the v3.0 signer, the v2 signer and the lineage root to be `b18a283d…`, with rollback false. At
step 2 it requires the current signer to be the new pin and the lineage root to be `b18a283d…`. Until step 1, the existing `release.yml` check refuses any rotated APK, which is the right failure.

## Trial owed before each step

- **Before step 1:** the release path, run with a throwaway key and lineage on two phones or emulators (API 29–32 and
  33+). An old-key build updates in place from GitHub's v3.1 APK and from a v3.1 contact over a peer update, in both
  directions between the two phones. Afterwards the API 33+ phone refuses an old-key build and a forked lineage (the
  emulator half passed on 2026-12-04). `fdroid build` and `fdroid update` pass the v3.1 APK in the buildserver image,
  and the F-Droid client offers it to an existing install.
- **Before step 2:** the same for the v3.0 layout, or the decoy layout if F-Droid agrees to it. The F-Droid client
  offers it, or does not, as T3 says.

## Amendment 2026-12-04 — rotate now, API 33 and later first

The maintainer asked for a plan to rotate now rather than wait for a trigger. NSA's PP-26-4956 tells national-security systems
to re-sign software now, and F-Droid has been slow to take !1863 and #1296. The maintainer doubts F-Droid will accept
the decoy layout, so step 1 is the one layout F-Droid carries today with nothing changed on its side: apksigner's
default v3.1 rotation, which covers phones on API 33 and later. Phones on API 29–32 rotate at step 2, which keeps the
2026-11-30 triggers. P-384 stands, now on the advisory's interim list, and P-256 is dropped. The peer-update release
signature moves from Ed25519 to SLH-DSA and gets its own ADR. Added: the three 2026-12-04 sections under "What was
checked", the decoy option, steps 1 and 2 in the decision, and the step 1 custody, guards and trial.

---
id: "2026-12.qu5z"
slug: knit-runs-its-own-f-droid-binary-repository-at-fdroid-getknit-app
title: "Knit runs its own F-Droid binary repository at fdroid.getknit.app"
date: 2026-12-07
topics: [release, fdroid, signing, distribution]
---

# ADR 2026-12.qu5z — Knit runs its own F-Droid binary repository at fdroid.getknit.app

Status: Accepted (2026-12-07)

**What was observed.** f-droid.org is Knit's only F-Droid channel, and it leaves four gaps:

- A release reaches F-Droid users days after it ships, once F-Droid's build queue gets to it.
- Pre-releases cannot be offered at all: fdroiddata must not name one (`context/distribution.md`, "Pre-releases").
- F-Droid never sees the slim APK. Its `Binaries:` names the full APK, so an F-Droid client on a slim phone offers the
  full build at the next version.
- ADR 2026-11.spw6's step 2 (a v3.0 rotation) reaches f-droid.org users only once fdroidserver indexes a signer's
  lineage (its T3).

**What changed.** Knit publishes two F-Droid *binary* repositories of its own, `https://fdroid.getknit.app/repo`
(full) and `https://fdroid.getknit.app/slim/repo` (slim), built with `fdroid update` from the APKs on GitHub Releases
and uploaded with `fdroid deploy`.

- **No rebuild.** The bytes are the ones `release.yml` signs with `knit-dist` and proves reproducible, so an install
  from our repo, f-droid.org, GitHub or a contact takes updates from any of them.
- **The set is computed, not kept.** GitHub Releases are the source of truth and the web server is a mirror.
  `scripts/fdroid-repo.py` picks the newest three stable Releases, plus up to three published pre-releases above the
  newest stable (full repo only, since pre-releases ship no slim APK). It also sets `CurrentVersionCode` to the
  newest stable itself, because fdroidserver would otherwise make the newest APK current, alphas included
  (`update.py:2512`). With `archive_older: 0`, a version that drops out is deleted on the server.
- **Pre-releases are Beta.** fdroidserver marks every version above `CurrentVersionCode` with
  `releaseChannels: ["Beta"]` (`index.py:702`). The F-Droid client offers those only to users who turn on unstable
  updates.
- **Each version gets a `Builds:` entry**, holding `versionName`, `versionCode` and `commit` only. fdroidserver
  attaches `changelogs/<versionCode>.txt` to a version in index-v2 only through its Builds entry; without one,
  index-v2 carries no "What's new". `fdroid update` builds nothing.
- **Where it runs.** `release:fdroid-repo` in `.gitlab-ci.yml` runs on skuld only, by hand, after the GitHub Release
  is public. The index key and the upload key are Protected variables, so they never unseal on a datacenter runner.
  The upload key is confined to the docroot by `rrsync -wo` on the server, and `fdroid.getknit.app` is a DreamHost
  user of its own, apart from getknit.app's.

**The index key is RSA-4096, and nothing post-quantum is possible.** The F-Droid client (fdroidclient 578cd5d,
`JarIndexVerifier`) verifies `entry.jar` through Android's own `java.util.jar.JarFile`: one signer, one
certificate, no SHA-1 or MD5 digests. Tested on 2026-12-06, on API 29, 34 and 37 emulators, with F-Droid-style JARs:

| Index key | Signing | API 29 / 34 / 37 |
| --- | --- | --- |
| RSA-4096, EC P-384, EC P-521 | apksigner v1, as `signindex.sign_jar` runs it | verify |
| ML-DSA-65, ML-DSA-87 | apksigner prints "Signed" and exits 0 with no signature written; hand-built with OpenSSL 3.5.6 CMS | fail; API 37 throws "cannot verify signature block" |
| SLH-DSA-SHA2-256s, -SHAKE-256f | apksigner cannot load the key; hand-built with OpenSSL CMS | fail, treated as unsigned |

- **Why ML-DSA fails on API 37.** Conscrypt there provides `ML-DSA-87`, but the JAR verifier asks for
  `SHA512withML-DSA-87`, which no provider has. SLH-DSA has no provider at all. Even a fix there would leave every
  phone below API 37 unable to read the repo, since the client supports API 24 and later.
- **Why not EC.** With a P-384 key, `fdroid update` exits 0 but leaves `index-v1.jar` and `index.jar` unsigned:
  `signindex.sign_jar` signs both with jarsigner and a hard-coded `SHA1withRSA`. EC is also on the inventory list of
  the December 2026 disclosures.
- **What RSA buys.** It keeps the index on a different hard problem from the APK key's P-384 destination (ADR
  2026-11.spw6). Forging an update to an existing install through our repo then needs both an RSA-4096 break (the
  index) and an EC break (the APK signature). A new install trusts the index alone. Its backstop is the `knit-dist`
  fingerprint published on getknit.app and in `assetlinks.json`.
- **The client accepts one signer only**, so a combined RSA + EC index signature is not an option.

**Hosting.** The repo is served as static files by the DreamHost Apache host that serves getknit.app. It already
served the 262 MB speech models with range requests over HTTP/2. The docroot is `~/fdroid.getknit.app` of its own,
so getknit.app's `rsync --delete` deploy can never reach it. `fdroid-repo/htdocs/.htaccess`, uploaded by the job,
does four things:

- forces HTTPS;
- refuses directory listings;
- sends `no-cache` on the index files and `diff/`, since a cached `entry.jar` is a release nobody is offered;
- marks APKs `immutable`, since an APK's name is never reused.

**Options weighed.**

- **IzzyOnDroid.** It hosts binaries for free, but its inclusion policy reserves about 30 MB per app, against
  Knit's 180 MB APK. It also reads `REQUEST_INSTALL_PACKAGES`, which peer updates declare, as a self-updater, which its
  criteria refuse (izzyondroid.org, App Inclusion Policy, read 2026-12-07).
- **GitHub Pages or a git mirror (`servergitmirrors`).** Both refuse files over 100 MB.
- **Building in GitHub Actions instead of GitLab.** That puts the non-rotatable index key into a repo-level secret
  on shared runners.

**What it costs.**

- **The index key cannot rotate.** fdroidserver#1296 has no index-signer rotation, so losing or replacing the key
  means every user re-adds the repo. It is kept like `knit-dist`: two offline copies, and a CI variable on one
  runner.
- **Space.** Five full APKs of about 180 MB and three slim of about 75 MB come to about 1.1 GB on the server, beside
  the 1.2 GB of models.
- **Bandwidth.** Every update is a full APK download per phone; DreamHost's bandwidth is unmetered under fair use.
- **A client with both repos added** takes Knit from the one the user picks on the app's page.
- **`InstallSource`** still reads `FDROID` for an install from our repo, because the installer package is the same.
- **ADR 2026-11.spw6 step 2.** The repo carries the rotated build only once the job's `FDROIDSERVER_COMMIT` moves to a
  lineage-aware fdroidserver (!1863 plus the v3.0 follow-up, local branch `v3.0-lineage` 869c3bb0) and
  `AllowedAPKSigningKeys` becomes a list. Step 1's v3.1 build needs nothing: stock fdroidserver indexes it under the
  old certificate.

**What keeps it true.**

- **`scripts/fdroid-repo.py` fails the run instead of publishing a wrong index.** It refuses when:
  - the index lists any other versionCodes than it picked (a version `AllowedAPKSigningKeys` filtered out included);
  - a pre-release lacks Beta, or a stable has it;
  - a version is indexed under a signer outside `AllowedAPKSigningKeys`;
  - a changelog is missing from index-v2;
  - `entry.jar` or `index-v1.jar` is signed by any key but `FDROID_REPO_FINGERPRINT`;
  - the keystore is not the pinned key;
  - the tag is not the newest stable or the newest pre-release.
  - an asset's URL is not exactly its GitHub Releases download URL, its size is implausible, or its `.sha256`
    holds anything but a SHA-256. `urlopen` follows `file:` too, so a hostile API answer could otherwise have
    the job read its own environment or a File variable into the log.
- **`scripts/test_fdroid_repo.py`** pins the selection rules. It runs in GitHub's doc-lint job and GitLab's
  `verify:doc-lint`.

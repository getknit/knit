#!/usr/bin/env python3
"""Build and publish Knit's own F-Droid binary repositories, fdroid.getknit.app/repo (full) and /slim/repo (slim).

GitHub Releases are the source of truth and the web server is a mirror: every run picks the APKs from the published
Releases, indexes them with `fdroid update`, checks the index against what it picked, then uploads with `fdroid
deploy` (APKs first, the index last). Any run can repair the server. Nothing is rebuilt: the APK bytes are the ones
release.yml signed and proved reproducible.

What each repo holds:
  full  the newest KEEP stable Releases' knit-X.Y.Z.apk, plus the newest KEEP published pre-releases above the newest
        stable. Those sit above CurrentVersionCode, so fdroidserver marks them Beta and the F-Droid client offers them
        only to users who turn on unstable updates.
  slim  the newest KEEP stable Releases' knit-X.Y.Z-slim.apk. Pre-releases ship no slim APK.
CurrentVersion is the newest stable Release, never left to fdroidserver, which would make the newest APK current,
alphas included. `archive_older: 0`: the set is the whole repo, and a version that drops out is deleted on deploy.

The index key (RSA-4096, see .agents/context/distribution.md) comes from FDROID_REPO_KEYSTORE with
FDROID_REPO_STORE_PASS / FDROID_REPO_KEY_PASS / FDROID_REPO_KEY_ALIAS; config.yml names the variables, so no secret is
written to disk. --expect-fingerprint pins the key's certificate SHA-256: a wrong keystore would publish a repo no
client that added ours will read. Needs fdroidserver (FDROID_CMD, default `fdroid`), plus keytool and jarsigner.

Usage:
    fdroid-repo.py --tag v2.14.0 --expect-fingerprint <sha256> --work DIR --dry-run
    fdroid-repo.py --tag v2.14.0 --expect-fingerprint <sha256> --work DIR \\
        --webroot <user>@fdroid.getknit.app:/ --ssh-key KEY
"""

from __future__ import annotations

import argparse
import hashlib
import importlib.util
import json
import os
import re
import shlex
import shutil
import subprocess
import sys
import urllib.request
from dataclasses import dataclass
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
APP_ID = "app.getknit.knit"
GITHUB_REPO = "getknit/knit"
KEEP = 3
TAG = re.compile(r"v(\d+\.\d+\.\d+(?:-(?:alpha|beta|rc)\.\d+)?)", re.ASCII)
# Only the APKs and their .sha256 files are taken from a Release; mapping files and anything else are ignored.
ASSET = re.compile(r"knit-[0-9a-z.+-]+\.apk(\.sha256)?", re.ASCII)
MAX_APK_BYTES = 400 * 1024 * 1024  # 2.14.0's full APK is 181 MB
# The .fdroid.yml keys a binary repo carries over. The rest (Builds, Binaries, Repo, UpdateCheck*, AutoUpdateMode)
# describe how f-droid.org builds and finds versions, which a repo built from our APKs has no use for.
METADATA_KEYS = (
    "Categories", "License", "AuthorName", "WebSite", "SourceCode", "IssueTracker", "Changelog", "Donate",
    "Liberapay", "AutoName", "AllowedAPKSigningKeys",
)

_spec = importlib.util.spec_from_file_location("version_code", Path(__file__).with_name("version-code.py"))
_vc = importlib.util.module_from_spec(_spec)
assert _spec.loader is not None
_spec.loader.exec_module(_vc)
version_code = _vc.version_code


@dataclass(frozen=True)
class Release:
    tag: str
    version: str
    code: int
    prerelease: bool
    assets: dict[str, tuple[str, int]]  # file name -> (download URL, size in bytes)


@dataclass(frozen=True)
class Pick:
    release: Release
    apk: str  # asset name

    @property
    def stable(self) -> bool:
        return not self.release.prerelease


def asset_url(tag: str, name: str) -> str:
    return f"https://github.com/{GITHUB_REPO}/releases/download/{tag}/{name}"


def parse_releases(api: list[dict]) -> list[Release]:
    """Published Releases with a Knit version tag, newest versionCode first. Drafts are left out even when the caller's
    token could see them: a draft's APK is not public, and a repo must never point at one.

    Each asset's URL must be exactly the one GitHub gives a Release asset of this repo. urlopen would otherwise follow
    whatever the API answer names, `file:` included: a hostile answer could point a .sha256 at the job's environment
    or at a File variable and have it read (security-reviewer, 2026-12-07)."""
    out = []
    for r in api:
        m = TAG.fullmatch(r.get("tag_name", ""))
        if r.get("draft") or not m:
            continue
        version = m.group(1)
        is_pre = "-" in version
        if bool(r.get("prerelease")) != is_pre:
            raise SystemExit(f"fdroid-repo: {r['tag_name']} is marked prerelease={r.get('prerelease')} on GitHub, "
                             f"but its version says otherwise")
        assets = {}
        for a in r.get("assets", []):
            name = a.get("name", "")
            if not ASSET.fullmatch(name):
                continue
            if a.get("browser_download_url") != asset_url(r["tag_name"], name):
                raise SystemExit(f"fdroid-repo: {r['tag_name']}'s asset {name} is not served from GitHub Releases")
            size = a.get("size")
            if not isinstance(size, int) or not 0 < size <= MAX_APK_BYTES:
                raise SystemExit(f"fdroid-repo: {r['tag_name']}'s asset {name} has an implausible size")
            assets[name] = (asset_url(r["tag_name"], name), size)
        out.append(Release(r["tag_name"], version, version_code(version), is_pre, assets))
    codes = [r.code for r in out]
    if len(codes) != len(set(codes)):
        raise SystemExit("fdroid-repo: two published Releases share a versionCode")
    return sorted(out, key=lambda r: r.code, reverse=True)


def select(releases: list[Release], keep: int = KEEP) -> tuple[Release, dict[str, list[Pick]]]:
    """The newest stable Release and each repo's APKs, newest first."""
    stable = [r for r in releases if not r.prerelease]
    if not stable:
        raise SystemExit("fdroid-repo: no published stable Release")
    current = stable[0]
    pre = [r for r in releases if r.prerelease and r.code > current.code][:keep]
    full, slim = [], []
    for r in pre + stable[:keep]:
        name = f"knit-{r.version}.apk"
        if name not in r.assets:
            raise SystemExit(f"fdroid-repo: {r.tag} has no {name}")
        full.append(Pick(r, name))
    for r in stable[:keep]:
        name = f"knit-{r.version}-slim.apk"
        if name in r.assets:  # releases before 2.11.0 shipped no slim APK
            slim.append(Pick(r, name))
    if not slim or slim[0].release is not current:
        raise SystemExit(f"fdroid-repo: {current.tag} has no knit-{current.version}-slim.apk")
    return current, {"full": full, "slim": slim}


def check_tag(tag: str, releases: list[Release]) -> None:
    """Run only from the newest stable or the newest pre-release tag. The run takes .fdroid.yml and the fastlane
    listing from its own tree, so a re-run of an older pipeline would put old metadata back on the server."""
    newest_stable = next((r for r in releases if not r.prerelease), None)
    newest_pre = next((r for r in releases if r.prerelease), None)
    allowed = {r.tag for r in (newest_stable, newest_pre) if r}
    if tag not in allowed:
        raise SystemExit(f"fdroid-repo: {tag} is not a published Release, or a newer one exists; run it from "
                         f"{' or '.join(sorted(allowed))}")


def fetch_releases() -> list[dict]:
    req = urllib.request.Request(f"https://api.github.com/repos/{GITHUB_REPO}/releases?per_page=100",
                                 headers={"Accept": "application/vnd.github+json", "User-Agent": "knit-fdroid-repo"})
    with urllib.request.urlopen(req, timeout=60) as r:
        return json.load(r)


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def download(url: str, size: int, dest: Path) -> None:
    """Fetch exactly `size` bytes, the size the API gave: a host that sends more is cut off, not left to fill the
    runner's disk."""
    tmp = dest.with_name(dest.name + ".part")
    req = urllib.request.Request(url, headers={"User-Agent": "knit-fdroid-repo"})
    got = 0
    with urllib.request.urlopen(req, timeout=600) as r, tmp.open("wb") as f:
        while chunk := r.read(min(1 << 20, size + 1 - got)):
            got += len(chunk)
            if got > size:
                break
            f.write(chunk)
    if got != size:
        tmp.unlink()
        raise SystemExit(f"fdroid-repo: {dest.name} arrived with {got} bytes, the Release lists {size}")
    tmp.replace(dest)


def fetch_apk(pick: Pick, repo_dir: Path) -> None:
    """Download the APK unless a copy with the published hash is already there, and check it against its .sha256."""
    sums = pick.release.assets.get(pick.apk + ".sha256")
    if not sums:
        raise SystemExit(f"fdroid-repo: {pick.release.tag} has no {pick.apk}.sha256")
    req = urllib.request.Request(sums[0], headers={"User-Agent": "knit-fdroid-repo"})
    with urllib.request.urlopen(req, timeout=60) as r:
        body = r.read(200).decode("ascii", "replace").split()
    # Never echo the body: whatever it holds is not ours to print.
    want = body[0].lower() if body else ""
    if not re.fullmatch(r"[0-9a-f]{64}", want, re.ASCII):
        raise SystemExit(f"fdroid-repo: {pick.apk}.sha256 does not hold a SHA-256")
    dest = repo_dir / pick.apk
    if dest.exists() and sha256_file(dest) == want:
        return
    print(f"fdroid-repo: downloading {pick.apk}", flush=True)
    download(*pick.release.assets[pick.apk], dest)
    got = sha256_file(dest)
    if got != want:
        dest.unlink()
        raise SystemExit(f"fdroid-repo: {pick.apk} hashes to {got}, its .sha256 says {want}")


def load_fdroid_yml() -> dict:
    import yaml

    return yaml.safe_load((ROOT / ".fdroid.yml").read_text(encoding="utf-8")) or {}


def allowed_keys(meta: dict) -> list[str]:
    keys = meta.get("AllowedAPKSigningKeys")
    keys = [keys] if isinstance(keys, str) else list(keys or [])
    if not keys or not all(re.fullmatch(r"[0-9a-f]{64}", k) for k in keys):
        raise SystemExit("fdroid-repo: .fdroid.yml's AllowedAPKSigningKeys is missing or malformed")
    return keys


def write_repo_config(repo: Path, name: str, url: str, webroot: str | None, ssh_key: str | None) -> None:
    import yaml

    config = {
        "repo_url": url,
        "repo_name": "Knit" if name == "full" else "Knit (slim)",
        "repo_description": (
            "Knit, the offline mesh messenger, from its developer: each release the day it ships, and pre-releases "
            "for anyone who turns on unstable updates. Every APK is the one published on GitHub Releases."
            if name == "full" else
            "Knit's slim build, from its developer: the radio messenger without the Internet features, calls, speech "
            "or translation. Every APK is the one published on GitHub Releases."),
        "archive_older": 0,
        "make_current_version_link": False,
        # The repos live at /repo and /slim/repo, not under fdroidserver's customary /fdroid/, which `fdroid deploy`
        # otherwise insists on (deploy.py, update_serverwebroots).
        "nonstandardwebroot": True,
        "repo_keyalias": {"env": "FDROID_REPO_KEY_ALIAS"},
        "keystore": os.environ.get("FDROID_REPO_KEYSTORE", ""),
        "keystorepass": {"env": "FDROID_REPO_STORE_PASS"},
        "keypass": {"env": "FDROID_REPO_KEY_PASS"},
    }
    if webroot:
        config["serverwebroot"] = [{"url": webroot}]
    if ssh_key:
        config["identity_file"] = ssh_key
    path = repo / "config.yml"
    path.write_text(yaml.safe_dump(config, sort_keys=False, allow_unicode=True), encoding="utf-8")
    path.chmod(0o600)  # fdroidserver refuses a config others can read


def write_metadata(repo: Path, meta: dict, current: Release, picks: list[Pick]) -> None:
    import yaml

    out = {k: meta[k] for k in METADATA_KEYS if k in meta}
    # One Builds entry per APK, oldest first, only so that index-v2 carries each version's changelogs/<code>.txt as
    # its whatsNew: fdroidserver attaches a changelog to a version only through its Builds entry. Nothing is built
    # (`fdroid update` never builds), and `commit` names the tag the APK was built from.
    out["Builds"] = [{"versionName": p.release.version, "versionCode": p.release.code, "commit": p.release.tag}
                     for p in sorted(picks, key=lambda p: p.release.code)]
    out["CurrentVersion"] = current.version
    out["CurrentVersionCode"] = current.code
    mdir = repo / "metadata"
    if mdir.exists():
        shutil.rmtree(mdir)
    mdir.mkdir()
    (mdir / f"{APP_ID}.yml").write_text(yaml.safe_dump(out, sort_keys=False, allow_unicode=True), encoding="utf-8")
    # fdroidserver reads a fastlane tree at metadata/<appid>/<locale>/ (insert_localized_app_metadata).
    shutil.copytree(ROOT / "fastlane" / "metadata" / "android", mdir / APP_ID)
    icons = repo / "repo" / "icons"
    icons.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(ROOT / "fastlane/metadata/android/en-US/images/icon.png", icons / "icon.png")


def fdroid(repo: Path, *args: str) -> None:
    cmd = shlex.split(os.environ.get("FDROID_CMD", "fdroid")) + list(args)
    print(f"fdroid-repo: [{repo.name}] {' '.join(cmd)}", flush=True)
    subprocess.run(cmd, cwd=repo, check=True)


def cert_fingerprint(jar: Path, sha1: bool = False) -> str:
    """The SHA-256 of the certificate that signed the JAR, after jarsigner has verified the signature.

    index-v1.jar is signed SHA1withRSA on purpose (old clients verify nothing else, `signindex.sign_jar`), which
    JDK 21 treats as unsigned; `sha1` lifts that one restriction the way fdroidserver's own java.security
    override does, and only for that file. entry.jar, which every current client reads, is checked as shipped."""
    cmd = ["jarsigner", "-verify", str(jar)]
    if sha1:
        policy = jar.parent.parent / ".java.security.sha1"  # outside repo/, never uploaded
        policy.write_text("jdk.jar.disabledAlgorithms=MD2, RSA keySize < 1024\n", encoding="utf-8")
        cmd[1:1] = [f"-J-Djava.security.properties={policy}"]
    v = subprocess.run(cmd, capture_output=True, text=True, check=False)
    if sha1:
        policy.unlink()
    if "jar verified." not in v.stdout:
        raise SystemExit(f"fdroid-repo: {jar} does not verify: {v.stdout.strip()} {v.stderr.strip()}")
    out = subprocess.run(["keytool", "-printcert", "-jarfile", str(jar)], check=True, capture_output=True,
                         text=True).stdout
    fps = re.findall(r"SHA256:\s*([0-9A-F:]{95})", out)
    if len(fps) != 1:
        raise SystemExit(f"fdroid-repo: {jar} carries {len(fps)} signer certificates, expected 1")
    return fps[0].replace(":", "").lower()


def keystore_fingerprint() -> str:
    out = subprocess.run(
        ["keytool", "-list", "-v", "-keystore", os.environ["FDROID_REPO_KEYSTORE"], "-alias",
         os.environ["FDROID_REPO_KEY_ALIAS"], "-storepass:env", "FDROID_REPO_STORE_PASS"],
        check=True, capture_output=True, text=True).stdout
    m = re.search(r"SHA256:\s*([0-9A-F:]{95})", out)
    if not m:
        raise SystemExit("fdroid-repo: keytool printed no SHA-256 fingerprint for the index key")
    return m.group(1).replace(":", "").lower()


def check_index(repo: Path, picks: list[Pick], current: Release, allowed: list[str], fingerprint: str) -> None:
    """The index lists exactly the picked versions, pre-releases as Beta, signed by the pinned key. A version
    fdroidserver dropped (AllowedAPKSigningKeys, an unreadable APK) fails here instead of vanishing from the repo."""
    rdir = repo / "repo"
    index = json.loads((rdir / "index-v2.json").read_text(encoding="utf-8"))
    versions = index["packages"][APP_ID]["versions"].values()
    got = {v["manifest"]["versionCode"]: v for v in versions}
    want = {p.release.code: p for p in picks}
    if set(got) != set(want):
        raise SystemExit(f"fdroid-repo: [{repo.name}] index lists {sorted(got)}, expected {sorted(want)}")
    for code, v in got.items():
        p = want[code]
        name = v["manifest"]["versionName"]
        if not re.fullmatch(re.escape(p.release.version) + r"([+-]slim)?", name):
            raise SystemExit(f"fdroid-repo: {p.apk} says versionName {name}, its tag says {p.release.version}")
        beta = v.get("releaseChannels") == ["Beta"]
        if beta != p.release.prerelease:
            raise SystemExit(f"fdroid-repo: {p.apk} has releaseChannels {v.get('releaseChannels')}")
        log = ROOT / "fastlane/metadata/android/en-US/changelogs" / f"{code}.txt"
        if log.exists() and not v.get("whatsNew", {}).get("en-US"):
            raise SystemExit(f"fdroid-repo: {p.apk} has a changelog, but the index carries no whatsNew for it")
        signer = v["manifest"].get("signer", {}).get("sha256", [])
        if not signer or signer[0] not in allowed:
            raise SystemExit(f"fdroid-repo: {p.apk} is indexed under signer {signer}, allowed {allowed}")
    meta = index["packages"][APP_ID]["metadata"]
    if meta.get("suggestedVersionCode", current.code) != current.code:
        raise SystemExit(f"fdroid-repo: [{repo.name}] suggests {meta.get('suggestedVersionCode')}, not {current.code}")
    for jar in ("entry.jar", "index-v1.jar"):
        fp = cert_fingerprint(rdir / jar, sha1=jar == "index-v1.jar")
        if fp != fingerprint:
            raise SystemExit(f"fdroid-repo: {jar} is signed by {fp}, expected {fingerprint}")
    # Only what fdroid deploy should upload stays in repo/: an APK left from an earlier set is deleted on the server.
    names = {p.apk for p in picks}
    for apk in rdir.glob("*.apk"):
        if apk.name not in names:
            raise SystemExit(f"fdroid-repo: stray {apk.name} in {rdir}")


def check_live(url: str, repo: Path) -> None:
    req = urllib.request.Request(f"{url}/index-v2.json", headers={"User-Agent": "knit-fdroid-repo",
                                                                  "Cache-Control": "no-cache"})
    with urllib.request.urlopen(req, timeout=60) as r:
        live = hashlib.sha256(r.read()).hexdigest()
    local = sha256_file(repo / "repo" / "index-v2.json")
    if live != local:
        raise SystemExit(f"fdroid-repo: {url}/index-v2.json is {live}, the deployed one is {local}")
    print(f"fdroid-repo: {url} serves the new index", flush=True)


def main(argv: list[str]) -> int:
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--tag", default=os.environ.get("CI_COMMIT_TAG"), help="the release tag this run is for")
    ap.add_argument("--work", type=Path, required=True, help="working directory, kept between runs for its tmp/")
    ap.add_argument("--expect-fingerprint", default=os.environ.get("FDROID_REPO_FINGERPRINT"),
                    help="SHA-256 of the index key's certificate (hex)")
    ap.add_argument("--url", default="https://fdroid.getknit.app", help="public base URL; /repo and /slim/repo")
    ap.add_argument("--webroot", help="rsync destination of the base URL, e.g. <user>@fdroid.getknit.app:/")
    ap.add_argument("--ssh-key", help="identity file for the upload")
    ap.add_argument("--htdocs", type=Path, default=ROOT / "fdroid-repo" / "htdocs",
                    help="files uploaded to the webroot itself (.htaccess)")
    ap.add_argument("--keep", type=int, default=KEEP)
    ap.add_argument("--dry-run", action="store_true", help="build and check both repos, upload nothing")
    a = ap.parse_args(argv)

    if not a.tag:
        ap.error("--tag (or CI_COMMIT_TAG) is required")
    if not a.expect_fingerprint or not re.fullmatch(r"[0-9a-f]{64}", a.expect_fingerprint.lower()):
        ap.error("--expect-fingerprint (or FDROID_REPO_FINGERPRINT) must be the 64-hex SHA-256 of the index key")
    if not a.dry_run and not a.webroot:
        ap.error("--webroot is required unless --dry-run")
    for var in ("FDROID_REPO_KEYSTORE", "FDROID_REPO_STORE_PASS", "FDROID_REPO_KEY_PASS", "FDROID_REPO_KEY_ALIAS"):
        if not os.environ.get(var):
            ap.error(f"{var} is not set")
    fingerprint = a.expect_fingerprint.lower()
    if keystore_fingerprint() != fingerprint:
        raise SystemExit("fdroid-repo: the keystore's certificate is not the pinned index key")

    releases = parse_releases(fetch_releases())
    check_tag(a.tag, releases)
    current, sets = select(releases, a.keep)
    meta = load_fdroid_yml()
    allowed = allowed_keys(meta)
    base = a.url.rstrip("/")
    targets = {"full": (f"{base}/repo", a.webroot), "slim": (f"{base}/slim/repo", a.webroot and
                                                             a.webroot.rstrip("/") + "/slim")}
    for name, picks in sets.items():
        url, webroot = targets[name]
        repo = a.work / name
        rdir = repo / "repo"
        rdir.mkdir(parents=True, exist_ok=True)
        print(f"fdroid-repo: [{name}] {', '.join(p.apk for p in picks)} (current {current.version})", flush=True)
        wanted = {p.apk for p in picks}
        for old in rdir.glob("*.apk"):
            if old.name not in wanted:
                old.unlink()
        for p in picks:
            fetch_apk(p, rdir)
        write_repo_config(repo, name, url, webroot, a.ssh_key)
        write_metadata(repo, meta, current, picks)
        fdroid(repo, "update")
        # status/ records the run (the runner's OS, its paths, the command line): nothing a client reads, and not
        # something to publish.
        shutil.rmtree(rdir / "status", ignore_errors=True)
        check_index(repo, picks, current, allowed, fingerprint)
    if a.dry_run:
        print(f"fdroid-repo: dry run, nothing uploaded; repos in {a.work}", flush=True)
        return 0
    for name in sets:
        fdroid(a.work / name, "deploy")
    if a.htdocs.is_dir():
        ssh = ["ssh", "-oBatchMode=yes", "-oIdentitiesOnly=yes"] + (["-i", a.ssh_key] if a.ssh_key else [])
        subprocess.run(["rsync", "--recursive", "--times", "--chmod=D755,F644", "-e", shlex.join(ssh),
                        f"{a.htdocs}/", a.webroot.rstrip("/") + "/"], check=True)
    for name in sets:
        check_live(targets[name][0], a.work / name)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

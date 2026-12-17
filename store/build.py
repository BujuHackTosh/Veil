#!/usr/bin/env python3
"""Builds store.json, the list the Veil Store reads, from catalog.json.

For each app it asks GitHub for the latest (non-pre) release, picks one APK per CPU type with the catalog's
file patterns, and checks each new APK once: GitHub's SHA-256, the pinned signing certificate, and the
package name. It reads the real version numbers from the APK, so TVs can compare them with what they have.
APKs already checked in the previous store.json are not downloaded again. An app whose new release fails a
check keeps its previous entry (TVs never see the failed release) and the run prints a warning.

  python3 build.py catalog.json store.json [previous-store.json]
Environment: GITHUB_TOKEN (optional, higher rate limit), AAPT2 and APKSIGNER (tool paths).
"""
import hashlib, json, os, re, subprocess, sys, tempfile, urllib.request

API = "https://api.github.com"
MAX_APK = 400 * 1024 * 1024
ABIS = ("armeabi-v7a", "arm64-v8a", "x86", "x86_64", "universal")
AAPT2 = os.environ.get("AAPT2", "aapt2")
APKSIGNER = os.environ.get("APKSIGNER", "apksigner")
# Each app's TV banner (taken from its APK once), shown before the app is installed.
ART = "https://raw.githubusercontent.com/trbrnt/Veil/main/store/art"
ART_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "art")


def warn(msg):
    print(f"::warning::{msg}" if os.environ.get("GITHUB_ACTIONS") else f"WARNING: {msg}", flush=True)


def get_json(url):
    req = urllib.request.Request(url, headers={"Accept": "application/vnd.github+json", "User-Agent": "veil-store"})
    if os.environ.get("GITHUB_TOKEN"):
        req.add_header("Authorization", "Bearer " + os.environ["GITHUB_TOKEN"])
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.load(r)


def download(url, to, size):
    if size > MAX_APK:
        raise ValueError(f"too big ({size} bytes)")
    req = urllib.request.Request(url, headers={"User-Agent": "veil-store"})
    h = hashlib.sha256()
    n = 0
    with urllib.request.urlopen(req, timeout=120) as r, open(to, "wb") as f:
        while chunk := r.read(1 << 20):
            n += len(chunk)
            if n > MAX_APK:
                raise ValueError("too big")
            h.update(chunk)
            f.write(chunk)
    return h.hexdigest()


def certs(apk):
    out = subprocess.run([APKSIGNER, "verify", "--print-certs", apk], capture_output=True, text=True, shell=os.name == "nt")
    if out.returncode != 0:
        raise ValueError("signature does not verify")
    # Older apksigner: "Signer #1 certificate SHA-256 digest: …"; build-tools 37+: "V2 Signer: certificate …".
    found = re.findall(r"^(?:V[\d.]+ )?Signer\b[^\n]*?certificate SHA-256 digest: ([0-9a-f]{64})\s*$", out.stdout, re.M)
    if not found:
        print(out.stdout[:600] + out.stderr[:300], flush=True)
    return list(dict.fromkeys(found))


def badging(apk):
    out = subprocess.run([AAPT2, "dump", "badging", apk], capture_output=True, text=True, encoding="utf-8", errors="replace")
    if out.returncode != 0:
        raise ValueError("can't read the APK")
    b = out.stdout
    pkg = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'", b, re.M)
    sdk = re.search(r"^(?:minSdkVersion|sdkVersion):'(\d+)'", b, re.M)
    native = re.search(r"^native-code: (.*)$", b, re.M)
    if not pkg or not sdk:
        raise ValueError("no package line")
    return {
        "package": pkg.group(1),
        "versionCode": int(pkg.group(2)),
        "versionName": pkg.group(3),
        "minSdk": int(sdk.group(1)),
        "abis": re.findall(r"'([^']+)'", native.group(1)) if native else [],
        "tv": "leanback-launchable-activity" in b,
    }


def display_version(name, tag):
    """1.1.2-0-gc530f5c5 → 1.1.2, 2026-09-17-release → 2026-09-17, but 1.2.0-arc.6.1 and 2.3.0-rc0 stay whole."""
    m = re.match(r"^(\d{4}-\d{2}-\d{2}|\d+(?:\.\d+)+)(-(?:arc|beta|rc|alpha)[\w.]*)?", name)
    return m.group(0) if m else tag.lstrip("vV")


def round_stars(n):
    """GitHub stars, rounded so store.json doesn't change on every run: 2 significant digits (41,443 → 41,000)."""
    if n < 100:
        return n
    step = 10 ** (len(str(n)) - 2)
    return round(n / step) * step


def check_catalog(cat):
    assert cat.get("v") == 1 and isinstance(cat.get("apps"), list), "bad catalog"
    ids = set()
    for a in cat["apps"]:
        assert re.fullmatch(r"[a-z0-9]{2,24}", a["id"]) and a["id"] not in ids, f"bad id {a.get('id')}"
        ids.add(a["id"])
        assert re.fullmatch(r"[A-Za-z0-9_.]+", a["package"]), a["id"]
        assert a["category"] in ("watch", "listen", "play", "home", "tools"), a["id"]
        assert re.fullmatch(r"[0-9a-f]{64}", a["cert"]), a["id"]
        assert re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", a["repo"]), a["id"]
        assert a["files"] and set(a["files"]) <= set(ABIS), a["id"]
        assert 0 < len(a["summary"]) <= 120 and 0 < len(a["name"]) <= 30, a["id"]


def build_app(a, prev, tmp):
    rel = get_json(f"{API}/repos/{a['repo']}/releases/latest")
    if rel.get("prerelease") or rel.get("draft"):
        raise ValueError("latest release is a pre-release")
    old = {f["url"]: f for f in (prev or {}).get("files", [])} if prev and prev.get("cert") == a["cert"] else {}
    files = []
    for abi, pattern in a["files"].items():
        found = [x for x in rel["assets"] if re.search(pattern, x["name"])]
        if len(found) != 1:
            raise ValueError(f"{abi}: {len(found)} files match")
        asset = found[0]
        digest = (asset.get("digest") or "").removeprefix("sha256:")
        url = asset["browser_download_url"]
        # Checked before: same file (GitHub's digest, or for older releases without one, same size). The TV
        # checks the exact SHA-256 anyway, so a file swapped under the same name can never be installed.
        if url in old and (old[url]["sha256"] == digest if digest else old[url]["size"] == asset["size"]):
            files.append(old[url])
            continue
        apk = os.path.join(tmp, f"{a['id']}-{abi}.apk")
        got = download(url, apk, asset["size"])
        if digest and got != digest:
            raise ValueError(f"{abi}: SHA-256 differs from GitHub's")
        signers = certs(apk)
        if a["cert"] not in signers:
            raise ValueError(f"{abi}: signed with another key ({', '.join(signers) or 'none'})")
        info = badging(apk)
        os.remove(apk)
        if info["package"] != a["package"]:
            raise ValueError(f"{abi}: package is {info['package']}")
        if not info["tv"]:
            raise ValueError(f"{abi}: no TV launcher entry")
        files.append({
            "abi": abi,
            "abis": info["abis"],
            "url": url,
            "sha256": got,
            "size": asset["size"],
            "versionCode": info["versionCode"],
            "versionName": info["versionName"],
            "minSdk": info["minSdk"],
        })
    first = files[0]
    art = next((f"{ART}/{a['id']}.{e}" for e in ("png", "webp") if os.path.exists(os.path.join(ART_DIR, f"{a['id']}.{e}"))), None)
    return {
        "id": a["id"],
        "name": a["name"],
        "package": a["package"],
        "category": a["category"],
        "summary": a["summary"],
        "repo": a["repo"],
        "cert": a["cert"],
        "version": display_version(first["versionName"], rel["tag_name"]),
        "released": rel["published_at"][:10],
        "stars": round_stars(get_json(f"{API}/repos/{a['repo']}").get("stargazers_count", 0)),
        "art": art,
        "files": files,
    }


def main():
    cat = json.load(open(sys.argv[1], encoding="utf-8"))
    check_catalog(cat)
    prev = {}
    if len(sys.argv) > 3 and os.path.exists(sys.argv[3]):
        try:
            prev = {a["id"]: a for a in json.load(open(sys.argv[3], encoding="utf-8"))["apps"]}
        except (ValueError, KeyError):
            warn("previous store.json unreadable, checking everything again")
    apps, failed = [], 0
    with tempfile.TemporaryDirectory() as tmp:
        for a in cat["apps"]:
            try:
                apps.append(build_app(a, prev.get(a["id"]), tmp))
                print(f"{a['id']}: {apps[-1]['version']}", flush=True)
            except Exception as e:  # one app's problem never blocks the others
                failed += 1
                warn(f"{a['id']}: {e}")
                p = prev.get(a["id"])
                if p and p.get("cert") == a["cert"] and p.get("package") == a["package"]:
                    apps.append(p)
    if not apps:
        sys.exit("no app passed")
    with open(sys.argv[2], "w", encoding="utf-8", newline="\n") as f:
        json.dump({"v": 1, "apps": apps}, f, indent=1, ensure_ascii=False)
        f.write("\n")
    print(f"{len(apps)} apps, {failed} with problems")


if __name__ == "__main__":
    main()

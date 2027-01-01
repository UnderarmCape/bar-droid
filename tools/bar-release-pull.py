"""The files of BAR's released game that the app patches, from BAR's own server, with no phone and no BAR install: the
morning check (remake-check.ps1 -Cdn) then runs while the dev phone is away (2027-01-01: both phones unreachable, BAR's
game five weeks newer than the last one checked).
    python -I tools/bar-release-pull.py <outdir> [--tag byar:test | --tag test-32018-ad135b9]   (a tag, or a release by its name's end)
        [--also luaui/include/x.lua ...]   more of BAR's files, to read what a patched one uses
<outdir> becomes a BAR data folder holding only those files (rapid/.../byar/versions.gz, packages/<md5>.sdp,
pool/<xx>/<rest>.gz), so make-*.py --bar-data <outdir> and remake-check/pull.py read it as they read BAR's install. Each
pool file is checked against its md5; one already there is kept (its name is its content's md5). Reads only public files
(as pr-downloader without the streamer, launch-bar.sh); nothing of BAR is run.
"""
import argparse
import concurrent.futures
import glob
import gzip
import hashlib
import os
import re
import sys
import time
import urllib.request

APP = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(APP, "app", "src", "main", "assets", "bardroid")
REPO = "https://repos-cdn.beyondallreason.dev/byar"
KINDS = {"phone-widget-": "luaui/widgets/", "phone-gadget-": "luarules/gadgets/"}


def wanted():
    """BAR's files the app copies (each make-*.py's FILE) or patches (phone-*.lua.patch), lower case as in the .sdp."""
    files = set()
    for tool in glob.glob(os.path.join(APP, "tools", "make-*.py")):
        with open(tool, encoding="utf-8") as f:
            m = re.search(r'^FILE = "([^"]+)"', f.read(), re.M)
        if m:
            files.add(m.group(1).lower())
    for path in glob.glob(os.path.join(ASSETS, "phone-*.lua.patch")):
        name = os.path.basename(path)
        prefix = next(k for k in KINDS if name.startswith(k))
        files.add((KINDS[prefix] + name[len(prefix):-len(".patch")]).lower())
    return files


def get(url):
    for left in (2, 1, 0):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "rapid-pull"}), timeout=20) as r:
                return r.read()
        except OSError as e:
            if left == 0 or getattr(e, "code", 0) == 404:
                raise
            time.sleep(1)


def put(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path + ".part", "wb") as f:
        f.write(data)
    os.replace(path + ".part", path)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out")
    ap.add_argument("--tag", default="byar:test")
    ap.add_argument("--also", nargs="*", default=[])
    args = ap.parse_args()
    versions = get(REPO + "/versions.gz")
    tag = None
    for line in gzip.decompress(versions).decode().splitlines():
        parts = line.split(",", 3)
        if parts[0] == args.tag or parts[-1].endswith(" " + args.tag):
            tag = parts
    if not tag:
        sys.exit(args.tag + " is not in BAR's version list")
    put(os.path.join(args.out, "rapid", "repos-cdn.beyondallreason.dev", "byar", "versions.gz"), versions)
    sdp = os.path.join(args.out, "packages", tag[1] + ".sdp")
    if not os.path.exists(sdp):
        put(sdp, get(REPO + "/packages/" + tag[1] + ".sdp"))
    with open(sdp, "rb") as f:
        data = gzip.decompress(f.read())
    want, have, i = wanted() | {f.lower() for f in args.also}, {}, 0
    while i < len(data):
        n = data[i]
        name = data[i + 1:i + 1 + n].decode().lower()
        if name in want:
            have[name] = data[i + 1 + n:i + 17 + n].hex()
        i += 1 + n + 16 + 8

    def pull(name):
        md5 = have[name]
        path = os.path.join(args.out, "pool", md5[:2], md5[2:] + ".gz")
        if os.path.exists(path):
            return 0
        raw = get(REPO + "/pool/" + md5[:2] + "/" + md5[2:] + ".gz")
        if hashlib.md5(gzip.decompress(raw)).hexdigest() != md5:
            raise ValueError(name + ": not the file its md5 names")
        put(path, raw)
        return 1

    with concurrent.futures.ThreadPoolExecutor(8) as pool:
        new = sum(pool.map(pull, sorted(have)))
    print("%s (%s): %d of BAR's files the app builds on, %d fetched" % (tag[3], args.tag, len(have), new))
    for name in sorted(want - set(have)):
        print("not in this release: " + name)


if __name__ == "__main__":
    main()

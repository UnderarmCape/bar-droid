"""The push guard: git runs it before every push (hooks/pre-push) and it refuses one that would publish private data.

2027-01-01: the repository turned out to be public with the owner's work log, Wi-Fi names, phone serials, home addresses,
e-mail address and his edit of BAR's icon in its history; the history was rewritten ("make sure it doesnt happene
again"). What a push would add, every commit not on GitHub yet, is read whole: files (also ones a later commit takes
out again), messages, who the commits name.

Refused:
- the private terms: every line of ..\\worklog-redact.txt and ..\\phone-device.txt (beside the checkout, never in it);
- files that stay on this PC: the work log, the owner's icon, his local settings, logins, keys;
- home-network and Tailscale addresses and user profile paths, in bar-droid only (the engine's history is BAR's too).
It names the file and the kind, never the value. It fails closed: no list, no Python, an error: no push.

    python -I tools/push-guard.py --install <repository> --terms <folder with the two lists> [--terms-only]
    python -I tools/push-guard.py --selftest
tools/github-sync.ps1 installs it into both repositories at every run (the hook is a copy inside .git: it holds for
every branch and worktree, whatever is checked out)."""
import os
import re
import shutil
import subprocess
import sys
import tempfile

LISTS = ("worklog-redact.txt", "phone-device.txt")
KEPT_HERE = re.compile(
    r"^docs/WORKLOG\.md$|^docs/worklog/|(^|/)ic_fg(_personal)?\.png$|"
    r"(^|/)(CLAUDE\.local\.md|local\.properties|bar-lobby-login[^/]*|phone-device\.txt|worklog-redact\.txt|adbkey)$|"
    r"(?<!^app/bardroid-debug)\.(jks|keystore|p12|pem)$", re.I)
PATTERNS = {
    "a home-network address": re.compile(rb"\b192\.168\.[0-9]{1,3}\.[0-9]{1,3}\b"),
    "a Tailscale address": re.compile(rb"\b100\.(?:6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])\.[0-9]{1,3}\.[0-9]{1,3}\b"),
    "a user profile path": re.compile(rb"\b[A-Za-z]:[\\/]{1,2}Users[\\/]{1,2}[A-Za-z0-9._-]+"),
}
NONE = re.compile(r"^0+$")


def git(*args, **kw):
    return subprocess.run(["git", *args], stdout=subprocess.PIPE, check=True, **kw).stdout


def config(key):
    r = subprocess.run(["git", "config", "--get", key], stdout=subprocess.PIPE)
    return r.stdout.decode("utf-8", "replace").strip()


def load_terms(folder):
    terms = []
    for name in LISTS:
        with open(os.path.join(folder, name), encoding="utf-8-sig") as fh:
            lines = [t.strip() for t in fh if t.strip() and not t.startswith("#")]
        terms += [t.split(":")[0] for t in lines] if name == "phone-device.txt" else lines
    if not terms:
        raise RuntimeError("the lists of private terms are empty")
    return re.compile(b"|".join(re.escape(t.encode()) for t in sorted(set(terms), key=len, reverse=True)), re.I)


def kinds(data, term, patterns, binary=False):
    found = ["a private term"] if term.search(data) else []
    if not binary:   # (busybox names an example address of its own)
        found += [k for k, r in patterns.items() if r.search(data)]
    return found


def check(updates, term, patterns):
    """What these (local sha, remote sha) updates would add to GitHub that must not be there."""
    have = []
    for name in git("remote").decode().split():
        if "github.com" in config("remote.%s.url" % name):
            have.append("--remotes=" + name)   # (on GitHub already: BAR's own engine history, earlier pushes)
    for _, remote in updates:
        known = subprocess.run(["git", "cat-file", "-e", remote + "^{commit}"], stderr=subprocess.DEVNULL).returncode == 0
        if not NONE.match(remote) and known:
            have.append(remote)
    tips = [local for local, _ in updates if not NONE.match(local)]
    if not tips:
        return [], 0
    span = tips + ["--not"] + have
    bad = set()
    commits = git("rev-list", *span).decode().split()
    for start in range(0, len(commits), 400):   # (who and what each commit says)
        raw = git("log", "--no-walk=unsorted", "--stdin", "--format=%h%x00%an <%ae>%n%cn <%ce>%n%B%x01",
                  input="\n".join(commits[start:start + 400]).encode())
        for entry in raw.split(b"\x01"):
            sha, _, text = entry.strip().partition(b"\x00")
            bad.update("commit %s, its message or author: %s" % (sha.decode(), k) for k in kinds(text, term, patterns))
    for tip in tips:   # (an annotated tag's own words)
        if git("cat-file", "-t", tip).strip() == b"tag":
            bad.update("the tag: " + k for k in kinds(git("cat-file", "tag", tip), term, patterns))
    # every path of every new commit (a file put back to an old version has no new blob), then every new blob
    names = git("log", "--stdin", "--no-walk=unsorted", "-m", "--root", "--name-only", "--diff-filter=d", "-z", "--format=",
                input="\n".join(commits).encode()) if commits else b""
    for p in {n.decode("utf-8", "replace").strip() for n in names.split(b"\0")}:
        if p and KEPT_HERE.search(p):
            bad.add("%s: stays on this PC" % p)
    blobs = {}
    for line in git("rev-list", "--objects", *span).decode("utf-8", "replace").splitlines():
        sha, _, path = line.partition(" ")
        if path:
            blobs.setdefault(sha, path)
    with tempfile.TemporaryFile() as ask:
        ask.write("".join(s + "\n" for s in blobs).encode())
        ask.seek(0)
        cat = subprocess.Popen(["git", "cat-file", "--batch"], stdin=ask, stdout=subprocess.PIPE)
        for sha, path in blobs.items():
            head = cat.stdout.readline().split()
            data = cat.stdout.read(int(head[2]))
            cat.stdout.read(1)
            if head[1] == b"blob":
                bad.update("%s: %s" % (path, k) for k in kinds(data, term, patterns, b"\0" in data[:8000]))
        cat.stdout.close()
        if cat.wait():
            raise RuntimeError("git cat-file failed")
    return sorted(bad), len(commits)


def hook():
    updates = [(p[1], p[3]) for p in (line.split() for line in sys.stdin) if len(p) == 4]
    folder = config("bardroid.guardTerms")
    if not folder:
        raise RuntimeError("bardroid.guardTerms is not set")
    bad, n = check(updates, load_terms(folder), {} if config("bardroid.guardTermsOnly") == "true" else PATTERNS)
    if bad:
        print("[push-guard] REFUSED, nothing was pushed: it would publish", file=sys.stderr)
        for b in bad[:25]:
            print("[push-guard]   " + b, file=sys.stderr)
        if len(bad) > 25:
            print("[push-guard]   and %d more" % (len(bad) - 25), file=sys.stderr)
        return 1
    print("[push-guard] %d new commits, nothing private in them" % n, file=sys.stderr)
    return 0


def install(repo, folder, terms_only):
    load_terms(folder)
    common = git("-C", repo, "rev-parse", "--path-format=absolute", "--git-common-dir").decode().strip()
    hooks = os.path.join(common, "hooks")
    os.makedirs(hooks, exist_ok=True)
    shutil.copyfile(os.path.abspath(__file__), os.path.join(hooks, "push-guard.py"))
    for key, value in (("guardTerms", os.path.abspath(folder)), ("guardTermsOnly", "true" if terms_only else "false"),
                       ("guardPython", sys.executable)):
        git("-C", repo, "config", "bardroid." + key, value.replace("\\", "/"))
    with open(os.path.join(hooks, "pre-push"), "w", encoding="ascii", newline="\n") as fh:
        fh.write('#!/bin/sh\n# tools/push-guard.py, installed by it: no push without its yes\n'
                 'py="$(git config --get bardroid.guardPython)"\n'
                 '"$py" -I "$(git rev-parse --path-format=absolute --git-common-dir)/hooks/push-guard.py" --hook || {\n'
                 '  echo "[push-guard] no push" >&2; exit 1; }\n')
    print("[push-guard] installed in " + common)


def selftest():
    """Real pushes to a throwaway bare repository; the planted values are made up and pieced together."""
    wrong = 0
    with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as top:
        lists, repo, far = (os.path.join(top, d) for d in ("lists", "repo", "far.git"))
        os.makedirs(lists)
        for name, text in ((LISTS[0], "# private\nPlantedNet\nme" + "@home.test\n"), (LISTS[1], "PLANTED" + "0001:5555\n")):
            with open(os.path.join(lists, name), "w", encoding="utf-8") as fh:
                fh.write(text)
        quiet = {"stderr": subprocess.DEVNULL}
        git("init", "-q", "--bare", far, **quiet)
        git("init", "-q", "-b", "main", repo, **quiet)

        def g(*a):
            return git("-C", repo, "-c", "core.autocrlf=false", *a, **quiet)
        for k, v in (("user.name", "T"), ("user.email", "t@users.noreply.github.com"), ("commit.gpgsign", "false")):
            g("config", k, v)
        g("remote", "add", "far", far)
        install(repo, lists, False)

        def commit(files, message="work", mail=None):
            for name, text in files.items():
                p = os.path.join(repo, *name.split("/"))
                os.makedirs(os.path.dirname(p), exist_ok=True)
                with open(p, "w", encoding="utf-8", newline="\n") as fh:
                    fh.write(text)
            g("add", "-A", "-f")
            g(*(["-c", "user.email=" + mail] if mail else []), "commit", "-q", "--allow-empty", "-m", message)

        def push(*refs):
            r = subprocess.run(["git", "-C", repo, "push", "far", *(refs or ("main",))], stdout=subprocess.PIPE,
                               stderr=subprocess.STDOUT)
            return r.returncode == 0, r.stdout.decode("utf-8", "replace")

        def case(what, want, got):
            nonlocal wrong
            ok, out = got
            leak = re.search("plantednet|planted0001|me@home", out, re.I)
            if ok != want or leak or (not want and "REFUSED" not in out):
                wrong += 1
                print("FAIL  %s: %s%s" % (what, "pushed" if ok else "refused", ", the value shown" if leak else ""))
            else:
                print("PASS  %s: %s" % (what, "pushed" if ok else "refused"))
        commit({"a.txt": "fine, the emulator's 10.0.2.2\n"})
        case("a clean push", True, push())
        for what, kw in (
                ("a private term in a file", {"files": {"b.txt": "on plantednet today\n"}}),
                ("a phone's serial", {"files": {"b.txt": "adb -s PLANTED" + "0001 shell\n"}}),
                ("a home address", {"files": {"b.txt": "adb connect 192.168" + ".77.5:5555\n"}}),
                ("a Tailscale address", {"files": {"b.txt": "adb connect 100.101" + ".7.5:4\n"}}),
                ("a profile path", {"files": {"b.txt": "C:\\" + "Users\\someone\\x\n"}}),
                ("the work log's page", {"files": {"docs/worklog/2027-01-01.md": "hello\n"}}),
                ("the work log", {"files": {"docs/WORKLOG.md": "hello\n"}}),
                ("the owner's icon", {"files": {"app/src/main/res/drawable-xxhdpi/ic_fg.png": "x"}}),
                ("a keystore", {"files": {"release.jks": "x"}}),
                ("a term in a message", {"files": {}, "message": "fixed on PlantedNet"}),
                ("the owner's e-mail as author", {"files": {}, "mail": "me" + "@home.test"})):
            commit(**kw)
            case(what, False, push())
            if what.startswith("a private"):   # (taken out again by a later commit: still in what would go up)
                commit({"b.txt": "nothing\n"})
                case("the same, taken out by a later commit", False, push())
                case("the same, as a new branch", False, push("main:refs/heads/other"))
                g("tag", "-f", "t1")
                case("the same, as a tag", False, push("refs/tags/t1"))
            g("reset", "-q", "--hard", "far/main")
        commit({"app/bardroid-debug.jks": "the public dev key", "a.txt": "more\n"})
        case("the public dev key, and a clean change", True, push())
        os.remove(os.path.join(lists, LISTS[0]))
        commit({"a.txt": "again\n"})
        ok, _ = push()
        wrong += ok
        print("%s  no list of private terms: %s" % ("FAIL" if ok else "PASS", "pushed" if ok else "refused"))
    print("push-guard selftest: " + ("ALL PASS" if not wrong else "%d FAILED" % wrong))
    return 1 if wrong else 0


if __name__ == "__main__":
    args = sys.argv[1:]
    if args[:1] == ["--hook"]:
        try:
            sys.exit(hook())
        except Exception as e:   # (never a push because the check broke)
            print("[push-guard] the check itself failed (%s)" % type(e).__name__, file=sys.stderr)
            sys.exit(1)
    if args[:1] == ["--selftest"]:
        sys.exit(selftest())
    if args[:1] == ["--install"] and "--terms" in args:
        install(args[1], args[args.index("--terms") + 1], "--terms-only" in args)
        sys.exit(0)
    sys.exit(__doc__)

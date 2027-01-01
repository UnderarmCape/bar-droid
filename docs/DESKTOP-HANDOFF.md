# Moving the work to the desktop

Kailil, 2027-01-01: "I need to make all work occur on this pc instead of the laptop. how do i make that happen." A chat
runs on the computer it was started on, so the move is a new chat on the desktop, over the copy of the project that is
already there (`C:\Tools\BARANDROID`, from 2026-11-24, with the toolchain, the keys and the engine's source).

## What Kailil does (once)

1. Plug the dev phone's USB cable into the desktop.
2. On the desktop, open the Claude app, the Code tab, a new session with the folder `C:\Tools\BARANDROID\bar-droid-app`.
3. Paste the message below. If it says GitHub is not signed in there, run `gh auth login` in a terminal when it asks.
4. Keep the laptop on until the new chat says the move is done. Then the laptop's chat can be archived.

```
All BAR Droid work moves to this PC from now on; the laptop's chat has stopped. Bring this copy up to date from
GitHub (UnderarmCape/bar-droid, branch main), then follow docs/DESKTOP-HANDOFF.md, "What the new chat does", and go on
with docs/DELIVERY.md fully autonomously: no questions, I am unavailable.
```

## What the new chat does

1. **The code.** `git status` first: nothing tracked was changed on the desktop on 2026-11-24; if something is now, keep
   it on a branch. Then `git pull --ff-only` on main. GitHub not signed in: the laptop's shared drive has the same
   commits (`git -c safe.directory=* pull --ff-only //KAILILLAPTOP/C/Tools/BARANDROID/bar-droid-app main`).
   The engine's source is `..\hailmary-work\recoil-src` (branches `bardroid/*`, UnderarmCape/bar-droid-engine).
2. **Files git does not carry** were copied on 2026-11-24 and only need a look: `CLAUDE.local.md`, `local.properties`,
   `..\phone-device.txt`, `..\worklog-redact.txt`, `..\personal\res`, `..\toolchain\home\.android` (adb's key, so the
   phones know this PC) and the release key `local.properties` names. Newer ones on the laptop win.
3. **The phone engine** `local.properties` (`bardroid.phoneEngine`) must be phone-2026.09.03-83a8536d37; a newer one is
   not cleared for a release (docs/ENGINE-DEFAULT.md).
4. **The memory.** The laptop's notes are in `%USERPROFILE%\.claude\projects\C--\memory` there, read over the shared
   drive. Copy the BAR ones (`bar-*.md`, and the general ones about how to work) this PC does not have into this PC's
   own memory folder with their lines in `MEMORY.md`. Never overwrite a note that is already here.
5. **Differences.** Python is under `AppData\Local\Programs\Python` (there is no `C:\Python314`); Pillow is needed for
   `tools/make-launcher-art.py` only. The GitHub CLI is the installed one (`tools/github-sync.ps1` finds it).
   "No BAR tests on the laptop" is the laptop's rule, with its own guard; here every BAR check still runs on the dev
   phone until Kailil says otherwise.
6. **Check it works:** `tools\devphone.ps1 status`, `tools\status-text-test.ps1`, `tools\launcher-pictures.ps1`,
   `"Build APK.bat" phone`, then a commit and `tools\github-sync.ps1`.
7. **One computer at a time** drives the phones and pushes: the dev phone's lock file is each computer's own.

## Done, 2027-01-01

The desktop has the work: the code, the files git does not carry (all the same as the laptop's), the phone engine
(phone-2026.09.03-83a8536d37), the notes, the dev phone on USB; status-text-test, input-mode-test, launcher-pictures and
the phone build pass. **The laptop's copy is out of date for good:** the history was rewritten that day (private data out,
CLAUDE.md "GitHub"), so never push from it or merge it in; to use the laptop again, clone afresh.

Then the open work: docs/DELIVERY.md, first "Kailil's asks of 2027-01-01" (nothing of it has run on a phone yet).

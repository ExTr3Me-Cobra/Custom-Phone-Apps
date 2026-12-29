# Cobra Keys

A rhythm game that runs in the phone's browser: tiles fall down four lanes in time with a song and you tap each one
as it reaches the line. Add a song from a Spotify or YouTube link, and the game listens to it and builds the levels.

**Play:** https://extr3me-cobra.github.io/Custom-Phone-Apps/ (an access key is needed). On an iPhone open it in Safari,
then Share, "Add to Home Screen". On Android use the browser's menu, "Add to Home screen".

There was an Android app as well. It was removed on 29 December 2026; the web game replaced it.

## What is where

* `docs/`: the game. `index.html` is the whole app, `levels.js` and `maker.js` build the levels, `sw.js` keeps it
  working offline and shows notifications. GitHub Pages serves this folder from this branch.
* `pc/`: the PC helper, **Cobra Keys Forge** (`forge.py`) and its installer.
* `tools/`: scripts for the song library, see `tools/README.md`.
* `archive/`: the first level generator, kept in case it is wanted back.

Songs are never stored on the public page. They live on the players' devices and in a private GitHub repository, the
song library, which also holds scores, ghosts, 1v1 invites and challenges.

## The PC helper

Spotify does not let other apps have a song's full audio, so a small program on a Windows PC gets it. It looks in the
song library every few seconds for links a phone left there, finds the closest match on YouTube (the record itself over
videos, live versions, covers and remixes, with the length checked), downloads it and puts it in the library. It also
sends the notifications for 1v1 invites and challenges.

**Install or update it** (safe to run again). Open PowerShell and paste:

```
irm https://raw.githubusercontent.com/ExTr3Me-Cobra/Custom-Phone-Apps/claude/cobra-keys-app/pc/install.ps1 | iex
```

* It lives as a green snake icon next to the clock. Click it for its window: the song library and what it is working on.
  It turns orange when the library is not connected.
* It starts with Windows, and Windows starts it again within two minutes if it is ever closed.
* It needs a GitHub token for the library: paste one into the **Song library** box once and press Save (a fine-grained
  token for that one repository, with "Contents: Read and write").
* It only makes outgoing connections. Nothing on the home network or the internet can reach it. Where its window cannot
  be shown, the same information is at http://localhost:47707 on that PC.
* It keeps yt-dlp up to date by itself. If downloads stop working, run the install line again.
* Download only what you have the right to.

On every change to it, the **PC helper check** workflow installs it on a Windows machine with the real installer and
tests it there. The tests can also be run with `python -m pytest pc/test_forge.py`.

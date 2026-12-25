# Loadout for the web

The Loadout Android app (`claude/loadout-app`) as a website you add to your Home Screen. It works on iPhone and Android, and offline after the first visit. No build step and no libraries: plain files.

## Putting it online (GitHub Pages)
Repository **Settings → Pages → Build and deployment → Deploy from a branch**, pick this branch and **/ (root)**, then Save. A minute later the site is at `https://<owner>.github.io/<repo>/`.

## First visit
The site asks **Android or iPhone?** and sets itself up for that phone (changeable in Settings → This phone).
- **iPhone:** open it in Safari, then Share → **Add to Home Screen**, before logging anything. Safari and the Home Screen icon keep separate data, so always open it from the icon afterwards.
- **Android:** tap **Install Loadout** (or Chrome's ⋮ menu → Add to Home screen).

## Where data lives
In the phone browser's own database. Nothing leaves the phone unless a backup is set up.
- **Settings → Your data → Save backup now** writes the same `backup.json` the Android app uses, so data moves both ways.
- **Automatic backup to a private repo** (Settings → Backup): after each change the site saves to `users/<username>/backup.json` in a private GitHub repo, with pictures under `users/<username>/pics/`. GitHub keeps every earlier version, and the site can restore any of them.

### Setting up the private repo backup
1. Create a **private** repo (tick "Add a README" so it isn't empty), for example `loadout-data`.
2. GitHub → Settings → Developer settings → Personal access tokens → **Fine-grained tokens** → Generate new token. Repository access: **Only select repositories** → that repo. Permissions: **Contents: Read and write**. Pick a long expiry.
3. On the phone: Settings → Backup → Set up, then enter `owner/loadout-data`, a username, and the token. They can be pasted as one line: `owner/loadout-data username token`.

The token is typed into the phone and stays in that phone's browser. Never put it in this repo. The site refuses a public repo.

## What's in
The welcome, Home (ranks, heatmap, calendar, stats), routines and the routine in progress (rest timer, stopwatch, warm-up and failure sets, typo and warm-up checks, rank-up pop-ups), summary with cheers, history, 741 exercises with pictures and muscle maps, making and editing exercises, your own photos, ranks and rank screens, body fat, 109 badges, 1 Rep Max mode, calculator, Reference Mode, share pictures, AI pictures, Hevy import, Recycle Bin, app lock, backup and restore.

## Ranks
The site ranks with the same table the Android app uses by default: `data/personal/standards.json` (551 exercises), built by `tools/build_standards.py` from the app's purged table plus the personal-use table for exercises the purged one lacks. This is the PERSONAL-USE (removable) data: part of it comes from sources that aren't free for commercial use, and this site serves it publicly. To remove it, delete `data/personal/` and run `python3 tools/build_sw.py`; the site then ranks with V1 (`data/standards.json`) alone.

## AI pictures
Settings → AI pictures takes an OpenAI API key. It is kept only in that phone's browser, never in a backup and never in this repo. With a key set, each exercise page and each routine gets an AI picture button, and Settings can make pictures for every exercise. Pictures are only made while the site is open: a website can't keep working in the background.

## Not in
Google Drive, picture packs, AI badge pictures and developer settings. A website can't choose a ringtone, and can't sound a rest alert while the phone is locked, so the screen is kept awake during a workout.

## Files
- `js/core.js`: logic translated from the Kotlin. `js/ui.js`: the shared kit (screens, saving, pop-ups, Recycle Bin). `js/f/*.js`: one file per feature. `js/store.js`: the phone's database. `js/rest.js`: rest timer. `js/bodymap.js`: heatmap.
- `sw.js` + `sw-files.js`: the offline copy. **Run `python3 tools/build_sw.py` after every change**, or phones keep the old version.
- `tools/build_data.py`: rebuilds the muscle shapes, thumbnails and icons from the Android app's files.

## Testing
```bash
python3 -m http.server 8123
```
```bash
for t in flow workout library ranks badges onerm tools settings sync aipics; do PORT=8123 node tools/test/$t.js; done
```
```bash
node tools/test/badge-rules.mjs && node tools/test/standards.mjs
```
```bash
npx eslint -c tools/eslint.config.mjs js
```
The tests drive a headless browser as an iPhone and as an Android phone, and use a pretend GitHub for the backup and a pretend OpenAI for AI pictures.

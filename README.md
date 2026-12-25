# Loadout for the web (proof of concept)

The core of the Loadout Android app (`claude/loadout-app`) as a website you add to your Home Screen. Works on iPhone and Android, and offline after the first visit. Plain HTML, CSS and JavaScript: no build step, no server, no accounts.

## Hosting it on GitHub Pages
Repository **Settings → Pages → Build and deployment → Deploy from a branch**, pick this branch and **/ (root)**, then Save.

## Where data lives
In the phone browser's own database (IndexedDB). Nothing is uploaded. Settings → **Save a backup** writes the same `backup.json` format as the Android app, and **Import** reads the Android app's backups (.zip or .json).

## What's in
Routines, workout logging, rest timer, stopwatch, warm-up and failure sets, history, calendar, 741 exercises, progress charts, ranks, rank-ups, muscle heatmap, backup and import.

## Not in yet
Badges, 1 Rep Max mode, share pictures, Google Drive, AI pictures, making or editing exercises, Hevy import, Recycle Bin, calculator, app lock. Rest alerts can't sound on a locked iPhone.

## Ranks
Uses the V1 standards only (`data/standards.json`). The Android app's personal-use tables are left out on purpose.

## Files
- `js/core.js`: logic translated from the Kotlin. `js/app.js`: screens. `js/store.js`: saving. `js/rest.js`: rest timer. `js/bodymap.js`: heatmap.
- `tools/build_data.py`: rebuilds the muscle shapes, thumbnails and icons from the Android app's files.
- `sw.js`: offline copy. **Raise `VERSION` with every change**, or phones keep the old one.
- Test locally: `python3 -m http.server`, then open http://localhost:8000.

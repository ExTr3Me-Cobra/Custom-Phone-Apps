# Level Generator 1 (kept in case we want it back)

`levels.js` and `maker.js` are the level generator exactly as it was in version 166 to 169 of the web app (commit `d9e0fc0d`), before Level Generator 2.0 (version 170). The levels it made for every song are kept in the private library, in `backup/generator-1/<song>.json`.

## How it worked
- It listened to the song in steps of about 12 ms and took a "hit" wherever the sound jumped a little above the half second or so around it.
- Tile times were rounded to those 12 ms steps, then moved to a beat, half, quarter or third where the song clearly plays on them.
- Lanes came from how bright a sound is next to its six neighbours on each side. Brightness is not pitch, so a guitar run zigzagged.
- Holds came from how long a note rang. Slides came from climbs in brightness, on Expert; the other levels took every 2nd, 3rd or 4th of them.

## What 2.0 does differently
- Pickier: a score learnt from 45,000 sounds says how likely a bump is a real sound. The quieter the part, the fewer tiles.
- Finer: tile times are read between the 12 ms steps.
- Lanes follow the notes, chosen for the whole song at once. Drums keep their own side.
- Holds are picked among the notes that really ring; the other thumb can keep tapping. More of them the harder the level.
- Patterns now and then, only where the song has the sounds for them: steady streams, staircases, trills (a thumb each), anchors, relays, snakes, drum grooves, a big slide into a drop, and the timekeeper (one thumb keeps the beat).
- For the 35 songs in the library at the time, the beats came from madmom, a trained beat tracker (such levels carry `"ear": 1`, and a rebuild keeps those beats). New songs use the app's own beat finder.

## Rolling back
1. Copy `levels.js` and `maker.js` from this folder over the ones in `docs/`. In `docs/levels.js` set `MAKER` to 6, so that it does not look older than what is there.
2. In a clone of the private library run `node tools/relevel.js <clone> --back generator-1`, look at the changes, and push them as one commit. Everyone's scores and ghosts stay.
3. Bump the version in `docs/index.html` and `docs/sw.js` and publish.

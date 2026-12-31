# Cobra Cannons

A 3D turn-based cannon duel for 1 to 4 players on islands that blow apart. It runs in the browser, on phones and PCs, and they
can play each other. The name is a working title. Inspired by an old pirate artillery game; the code, art and sound here are our own.

## What is where

* `docs/cannons/`: the game. No build step: these files are what is served.
  * `sim.js`: the rules (ground, shots, weapons, damage, gold, computer players). No graphics, no network.
  * `host.js`: runs a match (turns, time limit, winner). Only on the host's device.
  * `net.js`: signing in, rooms, and links between devices.
  * `view.js`: the 3D picture. `sound.js`: the sounds. `main.js` and `index.html`: screens and controls.
  * `lib/three.js`: the parts of three.js (MIT licence, `lib/LICENSE`) the game uses, made by `tools/three.sh`.
* `tests/`: `node --test tests/sim.test.mjs` for the rules; with Playwright, `node tests/solo.mjs <folder for pictures>` and
  `node tests/online.mjs duel`, `four` or `back` (coming back to a match) with a stand-in for the library.

## How online play works

The host's device works out every shot and sends the others the list of what happened, then the exact state, so screens cannot drift
apart. Devices talk directly (WebRTC). They find each other through small
files in the private repository `cobra-cannons-library`, on its `rooms` branch, which are deleted when the room closes. The sign-in is the one of
Cobra Keys, stored under the same names: both games are on the same github.io address, so whoever is signed in there is signed in here. The key
needs "Contents: Read and write" on that repository. There is no relay server: two devices on strict networks may not connect.

Raise `VERSION` in `net.js` when a change makes old and new copies unable to play together.

#!/bin/sh
# Rebuilds docs/cannons/lib/three.js: only the parts of three.js (MIT licence) that the game uses, made small.
#   npm i three@0.188.0 esbuild, with the list of parts in tools/three-parts.js
npx esbuild tools/three-parts.js --bundle --minify --format=esm --legal-comments=inline --outfile=docs/cannons/lib/three.js

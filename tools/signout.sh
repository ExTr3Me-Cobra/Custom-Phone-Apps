#!/bin/sh
# Signs a player out on every device that uses that username now, so they can sign in again under another one.
#   tools/signout.sh <folder of the library's clone> <username>
# Their phone sees it within seconds while the game is open (not in the middle of a song), or the next time it is opened.
# It needs version 205 or newer there. Nothing of theirs is deleted, and the same name can be signed in to again.
set -e
lib=$1; name=$2; [ -d "$lib" ] && [ -n "$name" ] || { sed -n '2,5p' "$0"; exit 1; }
slug=$(printf %s "$name" | tr 'A-Z' 'a-z' | sed 's/[^a-z0-9]\{1,\}/-/g; s/^-*//; s/-*$//' | cut -c1-24)
git -C "$lib" fetch -q origin main
if ! git -C "$lib" ls-tree -r --name-only origin/main | grep -Eq "^people/$slug\.(json|jpg)$|^(plays|push/subs)/$slug/"; then echo "No player called $slug. There are:"; git -C "$lib" ls-tree -r --name-only origin/main | sed -n 's#^people/\([a-z0-9-]*\)\..*#\1#p' | sort -u; exit 1; fi
spot=$(mktemp -d)/lib; git -C "$lib" worktree add -q --detach "$spot" origin/main
mkdir -p "$spot/signout"; echo "{\"at\":$(date +%s)000}" > "$spot/signout/$slug.json"
git -C "$spot" add "signout/$slug.json"; git -C "$spot" commit -qm "Sign out $slug"
n=0; until git -C "$spot" push -q origin HEAD:main; do n=$((n+1)); [ $n -lt 5 ] || exit 1; git -C "$spot" pull -q --rebase origin main; done
git -C "$lib" worktree remove --force "$spot"; echo "$slug is signed out."

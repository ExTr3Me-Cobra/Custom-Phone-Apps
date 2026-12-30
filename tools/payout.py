"""Cobra paid someone their bounties: takes the money off that player's wallet.

  python3 tools/payout.py <library clone>                      shows every wallet
  python3 tools/payout.py <library clone> <player> [dollars]   writes the payout (all of it when no amount is given) and pushes it

Payouts are only ever added to bounties/paid.json. The game shows a wallet only while there is money in it."""
import json, re, subprocess, sys, tempfile, time

lib, who, some = (sys.argv + [None, None])[1:4]
git = lambda *a, at=lib: subprocess.run(['git', '-C', at, *a], check=True, capture_output=True, text=True).stdout
git('fetch', '-q', 'origin', 'main')
files = git('ls-tree', '-r', '--name-only', 'origin/main').split('\n')
read = lambda path: json.loads(git('show', 'origin/main:' + path))
paid = read('bounties/paid.json') if 'bounties/paid.json' in files else []
cents = {}
for path in files:
    m = re.fullmatch(r'bounties/([a-z0-9]{6,24})/won\.json', path)
    if m:
        w = read(path)['who']
        cents[w] = cents.get(w, 0) + round(100 * read(f'bounties/{m[1]}/bounty.json')['dollars'])
for p in paid:
    cents[p['who']] = cents.get(p['who'], 0) - round(100 * p['dollars'])
if not who:
    print('\n'.join(f'{w}: ${c / 100:.2f}' for w, c in sorted(cents.items())) or 'Nobody has won a bounty yet.')
    sys.exit()
left, amount = cents.get(who, 0), round(100 * float(some)) if some else cents.get(who, 0)
if not 0 < amount <= left:
    sys.exit(f'{who} has ${left / 100:.2f}, so ${amount / 100:.2f} cannot be paid out.')
paid.append({'who': who, 'dollars': amount / 100, 'at': int(time.time() * 1000)})
tree = tempfile.mkdtemp()
git('worktree', 'add', '-q', '--detach', '--force', tree, 'origin/main')
try:
    with open(tree + '/bounties/paid.json', 'w') as f:
        json.dump(paid, f)
    git('add', 'bounties/paid.json', at=tree)
    git('commit', '-qm', 'Cobra Keys: a bounty was paid out', at=tree)
    git('push', '-q', 'origin', 'HEAD:main', at=tree)
finally:
    git('worktree', 'remove', '--force', tree)
print(f'{who}: paid ${amount / 100:.2f}, ${(left - amount) / 100:.2f} left')

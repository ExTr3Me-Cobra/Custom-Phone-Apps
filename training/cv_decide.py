"""Decides the digit-model recipe from cross-validation (cv_digits.py output in build/cv).

  python training/cv_decide.py build/cv  ->  build/cv/decision.json + build/cv/REPORT.md

Compares NEW with OLD (seed 1) on every real crop, out of fold:
- accuracy and log-loss, overall and per shipper;
- exact McNemar test on the crops where they disagree;
- 90% bootstrap range of the accuracy difference, resampling whole labels (paired);
- the noise floor: OLD seed 1 vs OLD seed 2, same statistics.
Rule (no hard cut-off): NEW wins if the lower edge of its 90% range is above -0.5 points AND its
accuracy gain is larger than the seed noise AND its log-loss is not worse beyond its own range AND it
is not worse on the damaged exam beyond the exam's own seed noise; a tie on the real crops goes to NEW
only if it reads clearly more of the damaged exam (owner, Dec 6: the exam counts in the decision).
A tie otherwise keeps OLD.

  python training/cv_decide.py build/cv <challenger> --can-stop
Early stop (owner, Dec 6): after 3+ Quiz Rounds, exit 10 if the rest can't change the winner: even if
every remaining round gave NEW its best round gain so far, it would not beat the seed noise.
The shipped model is the winning recipe retrained on all real crops for the median best epoch.
"""
import csv, glob, json, math, os, sys
import numpy as np


def load(d, run):
    rows = []
    for f in sorted(glob.glob(os.path.join(d, f"fold*_{run}.csv"))):
        rows += list(csv.DictReader(open(f)))
    cv = [r for r in rows if r["set"] == "cv"]
    cv.sort(key=lambda r: r["file"])
    exam = [r for r in rows if r["set"] == "exam"]
    def arr(rs):
        p = np.array([[float(r[f"p{i}"]) for i in range(10)] for r in rs]); y = np.array([int(r["digit"]) for r in rs])
        return p, y, [r["label"] for r in rs], [r["shipper"] for r in rs]
    return arr(cv), arr(exam)


def load_ups(d, run):
    """UPS digit crops scored out of fold (by sticker), keyed by row id; empty if the run had none."""
    out = {}
    for f in sorted(glob.glob(os.path.join(d, f"fold*_{run}.csv"))):
        for r in csv.DictReader(open(f)):
            if r["set"] == "ups":
                out[r["file"]] = (int(np.argmax([float(r[f"p{i}"]) for i in range(10)])) == int(r["digit"]), r["label"])
    return out


def ups_compare(d, chal):
    """UPS reading: challenger vs OLD and OLD seed noise on the same out-of-fold UPS digit crops."""
    o1, o2, c = load_ups(d, "old1"), load_ups(d, "old2"), load_ups(d, chal)
    keys = sorted(set(o1) & set(c))
    if not keys:
        return None
    acc = lambda R: 100.0 * sum(R[k][0] for k in keys) / len(keys)
    only_o = sum(o1[k][0] and not c[k][0] for k in keys); only_c = sum(c[k][0] and not o1[k][0] for k in keys)
    noise = abs(acc(o2) - acc(o1)) if set(keys) <= set(o2) else 0.0
    return {"n": len(keys), "stickers": len({o1[k][1] for k in keys}), "old": acc(o1), "chal": acc(c),
            "old2": acc(o2) if set(keys) <= set(o2) else None, "only_old": only_o, "only_chal": only_c,
            "p": mcnemar(np.array([o1[k][0] for k in keys]), np.array([c[k][0] for k in keys]))[0],
            "noise": noise}


def mcnemar(a_ok, b_ok):
    b = int((a_ok & ~b_ok).sum()); c = int((~a_ok & b_ok).sum()); n = b + c
    if n == 0: return 1.0, b, c
    k = min(b, c)
    p = 2 * sum(math.comb(n, i) for i in range(k + 1)) / 2 ** n
    return min(1.0, p), b, c


def boot(labels, a_ok, b_ok, a_ll, b_ll, n=2000, seed=0):
    rng = np.random.default_rng(seed)
    u = sorted(set(labels)); idx = {l: [] for l in u}
    for i, l in enumerate(labels): idx[l].append(i)
    groups = [np.array(idx[l]) for l in u]
    da, dl = [], []
    for _ in range(n):
        pick = np.concatenate([groups[j] for j in rng.integers(0, len(groups), len(groups))])
        da.append(b_ok[pick].mean() - a_ok[pick].mean()); dl.append(b_ll[pick].mean() - a_ll[pick].mean())
    return np.percentile(da, [5, 95]) * 100, np.percentile(dl, [5, 95])


def compare(A, B):
    (pa, y, lab, ship), (pb, _, _, _) = A, B
    a_ok = pa.argmax(1) == y; b_ok = pb.argmax(1) == y
    a_ll = -np.log(np.clip(pa[np.arange(len(y)), y], 1e-6, 1)); b_ll = -np.log(np.clip(pb[np.arange(len(y)), y], 1e-6, 1))
    p, b, c = mcnemar(a_ok, b_ok)
    ci, cil = boot(lab, a_ok, b_ok, a_ll, b_ll)
    return dict(acc_a=a_ok.mean() * 100, acc_b=b_ok.mean() * 100, diff=(b_ok.mean() - a_ok.mean()) * 100,
                ci=ci.tolist(), ll_a=a_ll.mean(), ll_b=b_ll.mean(), ll_ci=cil.tolist(), mcnemar_p=p,
                only_a=b, only_b=c, n=len(y))


def folds_done(d, runs):
    return sorted(int(os.path.basename(f)[4:].split("_")[0]) for f in glob.glob(os.path.join(d, f"fold*_{runs[0]}.csv"))
                  if all(os.path.exists(f.replace(f"_{runs[0]}.csv", f"_{r}.csv")) for r in runs))


def can_stop(d, chal, folds=5):
    done = folds_done(d, ["old1", "old2", chal])
    if len(done) < 3 or len(done) >= folds:
        return False
    gains, sizes = [], []
    for k in done:
        rows = {r: [x for x in csv.DictReader(open(os.path.join(d, f"fold{k}_{r}.csv"))) if x["set"] == "cv"] for r in ("old1", chal)}
        ok = {r: np.array([int(np.argmax([float(x[f"p{i}"]) for i in range(10)]) == int(x["digit"])) for x in v]) for r, v in rows.items()}
        gains.append((ok[chal].mean() - ok["old1"].mean()) * 100); sizes.append(len(ok[chal]))
    (cvo1, _), (cvo2, _), (cvn, _) = load(d, "old1"), load(d, "old2"), load(d, chal)
    floor = abs(compare(cvo1, cvo2)["diff"])
    n_done = sum(sizes); n_left = n_done / len(done) * (folds - len(done))
    best = (sum(g * n for g, n in zip(gains, sizes)) + max(gains) * n_left) / (n_done + n_left)
    print(f"after {len(done)} Quiz Rounds: NEW gain so far {sum(g * n for g, n in zip(gains, sizes)) / n_done:+.2f}, "
          f"best possible at this pace {best:+.2f}, seed noise {floor:.2f}")
    return best <= floor


def judge(d, chal, base):
    """One challenger against OLD: (wins, comparison, report lines)."""
    (cvo1, exo1), (cvo2, exo2), (cvn, exn) = base[0], base[1], load(d, chal)
    new = compare(cvo1, cvn); noise = compare(cvo1, cvo2)
    floor = abs(noise["diff"])
    # Damaged exam (the 5 fold models' reads of the never-trained exam crops): NEW minus OLD, against
    # the exam's own seed noise (OLD seed 1 vs 2), at least one crop's worth.
    exa = lambda E: float((E[0].argmax(1) == E[1]).mean() * 100) if len(E[1]) else 0.0
    ex_floor = max(abs(exa(exo1) - exa(exo2)), 100.0 / max(1, len(exo1[1])))
    ex_diff = exa(exn) - exa(exo1)
    cv_ok = new["ci"][0] > -0.5 and new["ll_ci"][1] <= 0.02
    wins = cv_ok and ex_diff >= -ex_floor and (new["diff"] > floor or (abs(new["diff"]) <= floor and ex_diff > ex_floor))
    # UPS recipe: its job is reading UPS digits. It wins when USPS reading holds (real crops within seed
    # noise, damaged exam not worse beyond its noise) and it reads clearly more UPS digits out of fold
    # (at least 3 more fixed than broken and more than OLD's own seed-to-seed change).
    up = ups_compare(d, chal)
    ups_line = []
    if up:
        ups_line = [f"UPS digits (out of fold by sticker, {up['n']} crops, {up['stickers']} stickers): OLD {up['old']:.1f}%, "
                    f"{chal.upper()} {up['chal']:.1f}%, OLD seed 2 {up['old2'] if up['old2'] is None else round(up['old2'], 1)}%; "
                    f"only OLD right {up['only_old']}, only {chal.upper()} right {up['only_chal']}, McNemar p={up['p']:.3f}.", ""]
    if chal.rstrip("0123456789") == "ups" and up:
        usps_holds = cv_ok and new["diff"] >= -floor and ex_diff >= -ex_floor
        wins = usps_holds and up["only_chal"] - up["only_old"] >= 3 and up["chal"] - up["old"] > up["noise"]
    per = {}
    for s in sorted(set(cvo1[3])):
        m = np.array([x == s for x in cvo1[3]])
        if m.sum() >= 20:
            per[s] = (float((cvo1[0][m].argmax(1) == cvo1[1][m]).mean() * 100), float((cvn[0][m].argmax(1) == cvn[1][m]).mean() * 100), int(m.sum()))
    C = chal.upper()
    rep = [f"## {C} vs OLD", "",
           f"| | OLD | {C} | OLD seed 2 (noise) |", "|---|---|---|---|",
           f"| accuracy | {new['acc_a']:.2f}% | {new['acc_b']:.2f}% | {noise['acc_b']:.2f}% |",
           f"| log-loss | {new['ll_a']:.4f} | {new['ll_b']:.4f} | {noise['ll_b']:.4f} |",
           f"| damaged exam (fold models, avg) | {exa(exo1):.1f}% | {exa(exn):.1f}% | {exa(exo2):.1f}% |", "",
           f"{C} - OLD: {new['diff']:+.2f} points, 90% range [{new['ci'][0]:+.2f}, {new['ci'][1]:+.2f}], "
           f"McNemar p={new['mcnemar_p']:.3f} (only OLD right {new['only_a']}, only {C} right {new['only_b']}); "
           f"log-loss change 90% range [{new['ll_ci'][0]:+.4f}, {new['ll_ci'][1]:+.4f}].",
           f"Seed noise (OLD vs OLD): {noise['diff']:+.2f} points, p={noise['mcnemar_p']:.3f}.",
           f"Damaged exam: {C} - OLD {ex_diff:+.1f} points (exam seed noise {ex_floor:.1f}); counted in the decision.", "",
           *ups_line,
           f"Per shipper (OLD / {C} / crops): " + "; ".join(f"{k} {v[0]:.1f}/{v[1]:.1f} ({v[2]})" for k, v in per.items()), "",
           f"{C}: {'WINS' if wins else 'does not win'}.", ""]
    return wins, new, noise, rep


def main():
    d = sys.argv[1] if len(sys.argv) > 1 else "build/cv"
    # One challenger run or several, comma-separated (e.g. new1,real1,fonts1): each is judged against
    # OLD by the same rule; among winners the largest out-of-fold gain is chosen.
    chals = [c for c in (sys.argv[2] if len(sys.argv) > 2 else "new1").split(",") if c]
    if "--can-stop" in sys.argv:
        sys.exit(10 if all(can_stop(d, c) for c in chals) else 0)
    base = (load(d, "old1"), load(d, "old2"))
    res = {c: judge(d, c, base) for c in chals}
    winners = [c for c in chals if res[c][0]]
    best = max(winners, key=lambda c: res[c][1]["diff"]) if winners else None
    recipe = best.rstrip("0123456789") if best else "old"
    run = best or "old1"
    epochs = int(np.median([json.load(open(f))["best_epoch"] for f in glob.glob(os.path.join(d, f"fold*_{run}.json"))]))
    n = res[chals[0]][1]["n"]
    rep = [f"# Digit model: recipe comparison (5-fold, out of fold, {n} real crops)", ""]
    for c in chals:
        rep += res[c][3]
    rep.append(f"**Decision: recipe {recipe.upper()}**, final model on all real crops for {epochs} epochs.")
    open(os.path.join(d, "REPORT.md"), "w").write("\n".join(rep) + "\n")
    new, noise = (res[best] if best else res[chals[0]])[1:3]
    json.dump({"recipe": recipe, "epochs": epochs, "new": new, "noise": noise,
               "challengers": {c: {"wins": bool(res[c][0]), "diff": float(res[c][1]["diff"])} for c in chals}},
              open(os.path.join(d, "decision.json"), "w"), indent=1)
    print("\n".join(rep))
    _live(d, chals, res, base, recipe, epochs)


def _live(d, chals, res, base, recipe, epochs):
    """Runner dashboard only (display; the decision is already written): the real Digit Crops where OLD and the
    challenger read differently (frame green = the challenger right, red = OLD right), the fold grid, the numbers."""
    if not os.environ.get("LR_OUT"):
        return
    try:
        here = os.path.dirname(os.path.abspath(__file__))
        if here not in sys.path:
            sys.path.append(here)   # python -I leaves the script's folder off the path
        import livefeed
        from PIL import Image
        c = chals[0]
        rows = {r: [x for f in sorted(glob.glob(os.path.join(d, f"fold*_{r}.csv"))) for x in csv.DictReader(open(f)) if x["set"] == "cv"]
                for r in ("old1", c)}
        by = {x["file"]: x for x in rows[c]}
        crops, ok, reads, truth = [], [], [], []
        for x in rows["old1"]:
            y = by.get(x["file"])
            if y is None:
                continue
            po = int(np.argmax([float(x[f"p{i}"]) for i in range(10)])); pn = int(np.argmax([float(y[f"p{i}"]) for i in range(10)]))
            t = int(x["digit"])
            if po != pn and (po == t or pn == t):
                fp = os.path.join(here, "real_crops", x["file"])
                if os.path.exists(fp) and len(crops) < 96:
                    crops.append(np.asarray(Image.open(fp).convert("L").resize((32, 32))))
                    ok.append(pn == t); reads.append(pn); truth.append(t)
        panels = []
        if crops:
            livefeed.image("disagree.ppm", livefeed.wall(np.stack(crops), ok, cols=12, scale=2, reads=reads, truth=truth))
            panels.append(("disagree.ppm", f"real Digit Crops where OLD and {c.upper()} disagree: green = {c.upper()} right, "
                                           f"red = OLD right (number = {c.upper()}'s read, /true when wrong)"))
        if os.path.exists(os.path.join(os.environ["LR_OUT"], "live", "folds.ppm")):
            panels.append(("folds.ppm", "Quiz Rounds x recipes"))
        stats = []
        for ch in chals[:3]:
            stats.append((f"{ch.upper()} vs OLD", f"{res[ch][1]['diff']:+.2f} pts", "#22c55e" if res[ch][0] else "#f59e0b"))
        stats.append(("Seed noise", f"{abs(res[chals[0]][2]['diff']):.2f} pts", "#a78bfa"))
        stats.append(("Decision", f"{recipe.upper()}, {epochs} lessons", "#e6edf3"))
        livefeed.show(title="Training Method Test: deciding the recipe", step=f"Decision: recipe {recipe.upper()} for {epochs} lessons",
                      panels=panels, stats=stats, progress="1")
    except Exception:
        pass

if __name__ == "__main__":
    main()

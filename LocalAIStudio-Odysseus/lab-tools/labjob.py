"""Claude's side of Demi Lab: build a test round (job file) for the private repository.

  python3 labjob.py baseline <captured-requests.jsonl>      # refresh baseline.json from a real app request
  python3 labjob.py make <id> <tests.json> [--note TEXT] [--system FILE] [--no-tools] [--unfiltered] [--app [--files] [--params JSON]]

--app sends the round through the running Medusa app (a test chat: tools not run, no memory).
Without --system it uses the instructions built into the installed app.

baseline.json holds what Medusa really sends the model for a normal chat with Internet off:
Demi's full instructions, the tool list and the sampling settings. A round changes only the
instructions (--system), so results show the effect of that change alone.
"""
import argparse, json, sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
KEEP = ("temperature", "top_p", "top_k", "presence_penalty", "frequency_penalty", "max_tokens", "think")


def baseline(path: str) -> None:
    rows = [json.loads(l) for l in open(path, encoding="utf-8") if l.strip()]
    body = [r["body"] for r in rows if r["path"] == "/v1/chat/completions"][-1]
    out = {"system": body["messages"][0]["content"], "tools": body.get("tools", []),
           "params": {k: body[k] for k in KEEP if k in body}}
    (HERE / "baseline.json").write_text(json.dumps(out, indent=1, ensure_ascii=False), encoding="utf-8")
    print(len(out["system"]), "chars,", len(out["tools"]), "tools,", out["params"])


def make(a) -> None:
    base = json.loads((HERE / "baseline.json").read_text(encoding="utf-8"))
    tests = json.loads(Path(a.tests).read_text(encoding="utf-8"))
    tests = [{k: t[k] for k in ("id", "title", "turns", "picture") if k in t} for t in tests]   # "expect" stays here, for grade.py
    job = {"v": 1, "id": a.id, "note": a.note, "model": a.model or ("unfiltered" if a.unfiltered else "main"),
           "system": Path(a.system).read_text(encoding="utf-8") if a.system else base["system"],
           "tools": [] if a.no_tools else base["tools"], "params": base["params"], "tests": tests}
    if a.app:        # through the real Medusa app: it supplies tools and settings itself
        job = {"v": 1, "id": a.id, "via": "app", "note": a.note, "model": job["model"],
               "system": Path(a.system).read_text(encoding="utf-8") if a.system else "", "tests": tests}
        if a.files:  # she may read the made-up folder lab/files, nothing else
            job["files"] = True
        if a.params:
            job["params"] = json.loads(a.params)
        if a.effort:
            job["effort"] = a.effort
        if a.internet:
            job["internet"] = True
        if a.real:
            job["real"] = True
        if a.viper or a.look:
            job["viper"] = True      # picture test: Demi's picture tool really runs, on the lab's stock picture
        if a.look:
            job["look"] = True       # the picture model looks before and after
    sys.stdout.write(json.dumps(job, ensure_ascii=False))


ap = argparse.ArgumentParser()
sub = ap.add_subparsers(dest="cmd", required=True)
b = sub.add_parser("baseline"); b.add_argument("path")
m = sub.add_parser("make"); m.add_argument("id"); m.add_argument("tests"); m.add_argument("--note", default=""); m.add_argument("--effort", choices=["off", "low", "medium", "high"]); m.add_argument("--internet", action="store_true")
m.add_argument("--real", action="store_true"); m.add_argument("--viper", action="store_true"); m.add_argument("--look", action="store_true"); m.add_argument("--system"); m.add_argument("--model", choices=["main", "unfiltered"]); m.add_argument("--no-tools", action="store_true"); m.add_argument("--app", action="store_true"); m.add_argument("--files", action="store_true"); m.add_argument("--params"); m.add_argument("--unfiltered", action="store_true")
args = ap.parse_args()
baseline(args.path) if args.cmd == "baseline" else make(args)

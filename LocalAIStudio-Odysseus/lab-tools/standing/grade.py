"""Grade a standing-check result against the expectations in core.json / web.json.

    python3 grade.py core.json results/<id>.json

The standing check is the same short set run after every Medusa update, so a bug that was
fixed once is noticed the day it comes back. Each turn can expect: "any" (the reply holds one
of these, case ignored), "tools" (one of these was called), "not_tools" (none of these was),
"no_tools" (nothing was called), "min_chars", "max_seconds". Every turn must have a reply.
"""
import json, sys

tests = {t["id"]: t for t in json.load(open(sys.argv[1], encoding="utf-8"))}
result = json.load(open(sys.argv[2], encoding="utf-8"))
bad = 0
for test in result.get("tests", []):
    spec = tests.get(test.get("id"))
    if not spec:
        continue
    for i, turn in enumerate(test.get("turns", [])):
        want = (spec.get("expect") or [])[i] if i < len(spec.get("expect") or []) else {}
        reply = str(turn.get("reply") or "")
        called = [c.get("name") for c in (turn.get("tool_calls") or [])]
        why = []
        if not reply.strip():
            why.append("no reply")
        if turn.get("error"):
            why.append("error: " + str(turn["error"])[:80])
        if want.get("any") and not any(w.lower() in reply.lower() for w in want["any"]):
            why.append("reply lacks " + " / ".join(want["any"]))
        if want.get("tools") and not set(want["tools"]) & set(called):
            why.append("did not call " + " or ".join(want["tools"]))
        if want.get("not_tools") and set(want["not_tools"]) & set(called):
            why.append("called " + ", ".join(sorted(set(want["not_tools"]) & set(called))))
        if want.get("no_tools") and called:
            why.append("called " + ", ".join(called))
        if len(reply) < want.get("min_chars", 0):
            why.append("reply too short")
        if want.get("max_seconds") and (turn.get("seconds") or 0) > want["max_seconds"]:
            why.append("took %ds (limit %ds)" % (turn.get("seconds") or 0, want["max_seconds"]))
        bad += bool(why)
        print("%-4s turn %d  %4ds  %s  %s" % (test["id"], i + 1, turn.get("seconds") or 0,
              "FAIL" if why else "ok  ", "; ".join(why) or reply[:70].replace("\n", " ")))
print("\n%d problem(s)" % bad)

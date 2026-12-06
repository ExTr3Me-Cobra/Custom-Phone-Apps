#!/usr/bin/env python3
"""Token audit of a Claude Code session transcript (owner's request, Dec 6: part of SOP step 10).

Usage: python3 -I tools/token_audit.py <session.jsonl> [--top 15]
(the transcript is under ~/.claude/projects/<dir>/<session>.jsonl in the session's machine)

Prints: total tokens (new input, cache writes, cache reads, output); which tools brought the most text
into the context (every later turn re-reads it, so big results cost many times over); the largest
single tool results; the turns with the most output. Read only; prints no file contents.
"""
import json, sys, collections

def text_len(c):
    if isinstance(c, str): return len(c)
    if isinstance(c, list): return sum(text_len(x.get("text", "")) if isinstance(x, dict) else 0 for x in c)
    return 0

def main():
    path = sys.argv[1]; top = int(sys.argv[sys.argv.index("--top") + 1]) if "--top" in sys.argv else 15
    tot = collections.Counter(); calls = {}       # tool_use id -> (tool name, short description)
    by_tool = collections.Counter(); n_tool = collections.Counter(); big = []; outs = []; seen = set()
    for line in open(path, encoding="utf-8", errors="replace"):
        try: d = json.loads(line)
        except ValueError: continue
        m = d.get("message")
        if not isinstance(m, dict): continue
        u = m.get("usage")
        if isinstance(u, dict) and m.get("id") not in seen:   # one reply is logged once per content block
            seen.add(m.get("id"))
            for k in ("input_tokens", "cache_creation_input_tokens", "cache_read_input_tokens", "output_tokens"):
                tot[k] += u.get(k) or 0
            outs.append((u.get("output_tokens") or 0, d.get("timestamp", "?")))
        c = m.get("content")
        if not isinstance(c, list): continue
        for b in c:
            if not isinstance(b, dict): continue
            if b.get("type") == "tool_use":
                inp = b.get("input") or {}
                desc = inp.get("description") or inp.get("file_path") or inp.get("pattern") or inp.get("query") or ""
                calls[b.get("id")] = (b.get("name", "?"), str(desc)[:70])
            elif b.get("type") == "tool_result":
                name, desc = calls.get(b.get("tool_use_id"), ("?", ""))
                n = text_len(b.get("content")); by_tool[name] += n; n_tool[name] += 1
                big.append((n, name, desc, d.get("timestamp", "?")))
    t = sum(tot.values())
    print(f"tokens: {t:,} total = new input {tot['input_tokens']:,} + cache writes {tot['cache_creation_input_tokens']:,}"
          f" + cache reads {tot['cache_read_input_tokens']:,} + output {tot['output_tokens']:,}")
    print(f"turns with usage: {len(outs)}; cache reads per turn (mean): {tot['cache_read_input_tokens'] // max(1, len(outs)):,}")
    print("\ntool results brought into context (characters; ~4 chars per token):")
    for name, n in by_tool.most_common(top):
        print(f"  {name}: {n:,} chars in {n_tool[name]} calls ({n // max(1, n_tool[name]):,} per call)")
    print(f"\nlargest single tool results:")
    for n, name, desc, ts in sorted(big, reverse=True)[:top]:
        print(f"  {n:>8,}  {name}  {desc}  ({ts[:16]})")
    print(f"\nturns with the most output tokens:")
    for n, ts in sorted(outs, reverse=True)[:min(top, 8)]:
        print(f"  {n:>7,}  ({ts[:16]})")

if __name__ == "__main__":
    main()

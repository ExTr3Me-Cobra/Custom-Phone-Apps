#!/usr/bin/env python3
"""Token audit of a Claude Code session transcript (owner's request, Dec 6: part of SOP step 10).

Usage: python3 -I tools/token_audit.py <session.jsonl> [--top 15]
(the transcript is under ~/.claude/projects/<dir>/<session>.jsonl in the session's machine)

Prints: total tokens (new input, cache writes, cache reads, output); which tools brought the most text
into the context (every later turn re-reads it, so big results cost many times over); the largest
single tool results; the turns with the most output. Audit K4 (Dec 14) adds: compactions (count, auto/manual, tokens
before/after, turns between), hook-forced turns, status-check calls, images that reached the main context.
Read only; prints no file contents.
"""
import json, sys, collections, re

STATUS = re.compile(r"\b(status|check|wait|poll|ping|queue|running|progress)\b", re.I)

def text_len(c):
    if isinstance(c, str): return len(c)
    if isinstance(c, list): return sum(text_len(x.get("text", "")) if isinstance(x, dict) else 0 for x in c)
    return 0

def main():
    path = sys.argv[1]; top = int(sys.argv[sys.argv.index("--top") + 1]) if "--top" in sys.argv else 15
    tot = collections.Counter(); calls = {}       # tool_use id -> (tool name, short description)
    by_tool = collections.Counter(); n_tool = collections.Counter(); big = []; outs = []; seen = set()
    compacts = []; hooked = collections.Counter(); status_calls = collections.Counter(); images = 0
    for line in open(path, encoding="utf-8", errors="replace"):
        try: d = json.loads(line)
        except ValueError: continue
        if d.get("subtype") == "compact_boundary":
            cm = d.get("compactMetadata") or {}
            compacts.append((d.get("timestamp", "?"), cm.get("trigger", "?"), cm.get("preTokens") or 0,
                             cm.get("postTokens") or 0, len(outs) - (compacts[-1][5] if compacts else 0), len(outs)))
        if d.get("subtype") == "stop_hook_summary" and d.get("preventedContinuation") is False and d.get("hasOutput"):
            hooked["stop hook with output"] += 1
        if d.get("isMeta") and d.get("type") == "user":
            hooked["hook/meta user turns"] += 1
        if d.get("isSidechain"):
            continue   # helper agents' own turns: their images and results stay out of the main context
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
                if STATUS.search(str(inp.get("description") or "")) or b.get("name") in ("TaskGet", "TaskList", "TaskOutput"):
                    status_calls[b.get("name", "?")] += 1
            elif b.get("type") == "tool_result":
                name, desc = calls.get(b.get("tool_use_id"), ("?", ""))
                n = text_len(b.get("content")); by_tool[name] += n; n_tool[name] += 1
                bc = b.get("content")
                if isinstance(bc, list):
                    images += sum(1 for x in bc if isinstance(x, dict) and x.get("type") == "image")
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
    print(f"\ncompactions: {len(compacts)} ({sum(1 for c in compacts if c[1] == 'auto')} auto)")
    if compacts:
        gaps = [c[4] for c in compacts]
        print(f"  context before (mean): {sum(c[2] for c in compacts) // len(compacts):,} tokens; after (mean): "
              f"{sum(c[3] for c in compacts) // len(compacts):,}; turns between (mean/min): {sum(gaps) // len(gaps)}/{min(gaps)}")
        for c in compacts[-5:]:
            print(f"  {c[0][:16]}  {c[1]}  {c[2]:,} -> {c[3]:,} after {c[4]} turns")
    print(f"hook-forced: " + ", ".join(f"{k} {v}" for k, v in hooked.items()) if hooked else "hook-forced: none")
    print(f"status-check calls: {sum(status_calls.values())} (" + ", ".join(f"{k} {v}" for k, v in status_calls.most_common(5)) + ")")
    print(f"images in the main context: {images}")
    print(f"\nturns with the most output tokens:")
    for n, ts in sorted(outs, reverse=True)[:min(top, 8)]:
        print(f"  {n:>7,}  ({ts[:16]})")

if __name__ == "__main__":
    main()

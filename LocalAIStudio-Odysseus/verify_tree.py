"""Verify a downloaded source tree against a pinned hash (line-ending insensitive)."""
import hashlib, os, sys

def tree_hash(root):
    rows = []
    for d, _, files in os.walk(root):
        for f in files:
            p = os.path.join(d, f)
            rel = os.path.relpath(p, root).replace(os.sep, "/")
            with open(p, "rb") as fh:
                data = fh.read().replace(b"\r\n", b"\n")
            rows.append((rel, hashlib.sha256(data).hexdigest()))
    rows.sort(key=lambda r: r[0])
    text = "\n".join(f"{r}\t{h}" for r, h in rows)
    return len(rows), hashlib.sha256(text.encode("utf-8")).hexdigest()

if __name__ == "__main__":
    n, h = tree_hash(sys.argv[1])
    if len(sys.argv) > 2:
        ok = (h == sys.argv[2] and (len(sys.argv) < 4 or str(n) == sys.argv[3]))
        print(f"{n} files, {h}: {'OK' if ok else 'MISMATCH'}")
        sys.exit(0 if ok else 1)
    print(n, h)

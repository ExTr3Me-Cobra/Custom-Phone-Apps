"""Hands the chunks a synthetic page recorded to recorder.Session, out of order as they can arrive, and lets
it write and join the pieces the way the app does. Used by tests/ad_pages/run.js.
Run: python tests/ad_pages/join.py <folder> <chunks.json> <rec_done info as JSON>"""
import json, random, sys, threading
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent.parent.parent))
import recorder  # noqa: E402

d, chunks, info = Path(sys.argv[1]), json.loads(Path(sys.argv[2]).read_text()), json.loads(sys.argv[3])
s = recorder.Session.__new__(recorder.Session)
s.tag, s.part, s.next_seq, s.pending, s.pieces, s.lost = 'test', d / 'recording.part', 0, {}, [], False
s.chunk_lock, s.finished = threading.Lock(), threading.Event()
random.Random(7).shuffle(chunks)
for seq, data, piece in chunks:
    s.chunk(seq, data, piece)
assert s.next_seq == len(chunks) and not s.pending, (s.next_seq, len(chunks))
if len(s.pieces) > 1 or (s.pieces and s.pieces[0] != 0):
    s._join_pieces(info)
print(json.dumps({'pieces': s.pieces, 'error': info.get('error'), 'left': sorted(p.name for p in d.iterdir())}))

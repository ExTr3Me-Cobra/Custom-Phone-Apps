#!/usr/bin/env python3
"""Short intake for an Export Last Label (single label; owner, Dec 16-17). Run with python3 -I.

  python3 -I tools/intake_last.py <export zip or folder> --out <new empty scratch folder> [--archive /home/user/labelrescue-photos]

Runs the same tools as the full intake on the one scan (tools/intake.py: unpack, summary, standing checks, archive to the private repo;
tools/scan_order.py --phone: timings + order check flags) and prints the short-intake checklist, so no step is left to memory.
"""
import argparse, os, subprocess, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
STEPS = """
SHORT INTAKE CHECKLIST (every line, in this order; deviating = ask the owner first)
 [ ] 1. Answer the owner's question about this label (what happened, why).
 [ ] 2. Archived to the private repo (exports/ + photos/<date>-last-<id>/, photos.list or ups.list line with the true number).
 [ ] 3. Scan order check above: every flag becomes a Scan Planner change behind a switch (Scan Order Lab, then Report Card).
 [ ] 4. Photo looked at by eye (helper agent): real damage on the number line? -> --damaged file (add_crops.py splits); label signs
        (postage_eye_notes.txt, PostageCues); 9261 29 dual-label sign line above.
 [ ] 5. Digit Crops: tools/crop_sheets.py -> helper-agent first pass -> Claude's check -> tools/add_crops.py --dry-run, then for real.
 [ ] 6. Review page: tools/review_page.py (number line pictures, yellow boxes, digit count check, browser test) -> publish.
        The new Digit Crops are Unconfirmed: NO training until the owner has marked them (Review Guard).
 [ ] 7. Research the problem, fix what is needed (switch + Report Card when answers could change); log it in CLAUDE.md.
 [ ] 8. tools/prepush.sh, push, wait_release.sh, link + push notification.
"""


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('export')
    ap.add_argument('--out', required=True)
    ap.add_argument('--archive')
    a = ap.parse_args()
    cmd = [sys.executable, '-I', os.path.join(ROOT, 'tools', 'intake.py'), a.export, '--out', a.out]
    if a.archive:
        cmd += ['--archive', a.archive]
    if subprocess.run(cmd).returncode:
        sys.exit('intake.py failed')
    folder = a.export if os.path.isdir(a.export) else a.out
    print('\n=== scan order check')
    subprocess.run([sys.executable, '-I', os.path.join(ROOT, 'tools', 'scan_order.py'), '--phone', folder])
    print(STEPS)


if __name__ == '__main__':
    main()

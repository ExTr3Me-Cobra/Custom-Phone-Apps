#!/usr/bin/env python3
"""Review page builder: everything a set of crops needs before it is published (owner, Dec 17). Run with python3 -I.

  python3 -I tools/review_page.py --review <scratch review/> [--export <name in photos/>] [--photos <file of path|true number>] [--no-cut]

1. Cutter: gradle CropsFromPhotoTest (FORCE=1) on the export's photos (--export: the photos.list lines of photos/<name>/; or --photos)
   -> digit_boxes.txt. Skipped with --no-cut (only re-check a page that is already built).
2. tools/review_numbers.py: number line pictures (numbers.json) + yellow digit boxes (boxes.json).
3. Checks, all must pass: every crop has a kind (usps / ups / stk / exam) and a number line picture; digit count and position of every
   crop; the page's files are in step (index.html is the one source of the page).
4. Browser test: the page is opened headless and every kind filter must show exactly the crops of that kind.
Exit 0 = ready: publish index.html, crops.json, numbers.json, boxes.json together (Artifact). Anything else: fix, don't publish.
"""
import argparse, collections, json, os, shutil, subprocess, sys, tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JS = r"""
const {chromium}=require('playwright');const fs=require('fs');const D=process.argv[2];
(async()=>{const b=await chromium.launch();const p=await b.newPage();
await p.route('**/*',r=>{const u=new URL(r.request().url());const f=D+'/'+(u.pathname.split('/').pop()||'index.html');if(fs.existsSync(f))r.fulfill({path:f});else r.abort()});
await p.goto('http://x.test/index.html');await p.waitForTimeout(5000);const o={};
for(const k of ['usps','ups','stk','exam']){await p.selectOption('#filter',k);await p.waitForTimeout(1200);o[k]=await p.locator('.t').count()}
// the yellow box must follow every Digit Crop opened, also when the next one is on the same number line (Dec 18: it stayed on the first digit)
o.box=await p.evaluate(()=>{const T=window.__lrTest,byFile=T.byFile,ovShow=T.ovShow,st=T.st;let bad=0,seen=0,first='';for(const k of ['usps','ups','stk','exam']){const f=document.querySelector('#filter');f.value=k;f.dispatchEvent(new Event('change'));
const visible=T.visible,nums=T.nums,dbox=T.dbox;for(let i=0;i<visible.length;i++){ovShow(i);const c=byFile.get(visible[i]);const nk=nums&&nums[c.t+'|'+c.k]?c.t+'|'+c.k:c.t;if(!nums||!nums[nk])continue;const b=(dbox[nk]||{})[c.p],y=st.querySelectorAll('.nlb');seen++;
const ok=b?(y.length===1&&Math.abs(parseFloat(y[0].style.left)-b[0]*100)<0.01&&Math.abs(parseFloat(y[0].style.top)-b[1]*100)<0.01):y.length===0;if(!ok){bad++;if(!first)first=c.t+' digit '+(c.p+1)}}}
return {seen,bad,first}});
console.log(JSON.stringify(o));await b.close()})();
"""


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--review', required=True)
    ap.add_argument('--export')
    ap.add_argument('--photos')
    ap.add_argument('--photos-repo', default='/home/user/labelrescue-photos')
    ap.add_argument('--no-cut', action='store_true')
    a = ap.parse_args()
    py = [sys.executable, '-I']
    if not a.no_cut:
        work = tempfile.mkdtemp(prefix='review-page-')
        lst = a.photos
        if a.export:
            lst = os.path.join(work, 'photos.txt')
            with open(lst, 'w') as o:
                for line in open(os.path.join(a.photos_repo, 'photos.list')):
                    f = line.strip().split('|')
                    if len(f) >= 2 and f[0].startswith('photos/%s/' % a.export):
                        o.write('%s|%s\n' % (os.path.join(a.photos_repo, f[0]), f[1]))
        if not lst or not os.path.getsize(lst):
            sys.exit('no photos: give --export <name> or --photos <file>')
        out = os.path.join(work, 'out')
        env = dict(os.environ, PHOTOS=os.path.abspath(lst), OUT=out, FORCE='1')
        print('cutter: %d photos (gradle, never beside another gradle run)' % sum(1 for _ in open(lst)))
        r = subprocess.run(['./gradlew', ':mltools:test', '--tests', '*.CropsFromPhotoTest', '--rerun', '-q'], cwd=ROOT, env=env, capture_output=True, text=True)
        if r.returncode or not os.path.exists(os.path.join(out, 'digit_boxes.txt')):
            sys.exit('cutter failed:\n' + (r.stdout + r.stderr)[-1500:])
        if subprocess.run(py + [os.path.join(ROOT, 'tools', 'review_numbers.py'), '--boxes', os.path.join(out, 'digit_boxes.txt'), '--review', a.review]).returncode:
            sys.exit('review_numbers.py failed')
    bad = []
    # the archive (Current Model / Current Test / approved earlier) is rebuilt from the folders every time
    if subprocess.run(py + [os.path.join(ROOT, 'tools', 'review_archive.py'), '--review', a.review]).returncode:
        bad.append('review_archive.py failed (archive.json)')
    crops = json.load(open(os.path.join(a.review, 'crops.json')))
    kinds = collections.Counter(c.get('k') for c in crops)
    if set(kinds) - {'usps', 'ups', 'stk', 'exam'}:
        bad.append('crops without a valid kind: %s' % {k: v for k, v in kinds.items() if k not in ('usps', 'ups', 'stk', 'exam')})
    if subprocess.run(py + [os.path.join(ROOT, 'tools', 'review_numbers.py'), '--review', a.review, '--check']).returncode:
        bad.append('number line pictures / digit count check / yellow boxes without an eye OK (above; eye pass: review_numbers.py --sheets, docs/intake-sop.md step 4)')
    # index.html is the page's one source (Dec 19: copying an older digit-crop-review.html over it threw away the Repeat Failures work).
    if 'id="rf"' not in open(os.path.join(a.review, 'index.html')).read() or '__lrTest' not in open(os.path.join(a.review, 'index.html')).read():
        bad.append('index.html has no Repeat Failures section or no window.__lrTest: wrong / old page file')
    js = os.path.join(tempfile.mkdtemp(prefix='review-js-'), 't.js')
    open(js, 'w').write(JS)
    r = subprocess.run(['node', js, a.review], capture_output=True, text=True, env=dict(os.environ, NODE_PATH=os.environ.get('NODE_PATH', '/usr/lib/node_modules:/usr/local/lib/node_modules')))
    try:
        seen = json.loads(r.stdout.strip().split('\n')[-1])
        for k in ('usps', 'ups', 'stk', 'exam'):
            if seen.get(k) != kinds.get(k, 0):
                bad.append('browser: filter %s shows %s, crops.json has %d (no marks load in the test, so all count as Unconfirmed)' % (k, seen.get(k), kinds.get(k, 0)))
        box = seen.pop('box', None)
        if not box or box['bad'] or (not box['seen'] and sum(kinds.values())):   # an emptied page (after a shipped training) has no box to show
            bad.append('browser: the yellow box shown does not match boxes.json for the opened Digit Crop (%s)' % box)
        print('browser test: %s' % seen)
        print('browser test, yellow box follows the opened Digit Crop: %s' % box)
    except Exception:
        bad.append('browser test did not run: ' + (r.stdout + r.stderr)[-300:])
    # marking safety (review page audit, Dec 19): marks before the saved ones loaded, other marks of a label, Ctrl keys, failed saves, rapid marks
    t = subprocess.run(['node', os.path.join(ROOT, 'tools', 'review_page_test.js'), a.review], capture_output=True, text=True,
                       env=dict(os.environ, NODE_PATH=os.environ.get('NODE_PATH', '/opt/node-tools/node_modules:/usr/lib/node_modules:/usr/local/lib/node_modules')))
    print(t.stdout.strip()[-900:])
    if t.returncode:
        bad.append('browser marking test failed: ' + (t.stdout + t.stderr)[-400:])
    if bad:
        print('\nNOT READY:\n  ' + '\n  '.join(bad))
        sys.exit(1)
    print('\nREADY: publish index.html, crops.json, numbers.json, boxes.json, archive.json')


if __name__ == '__main__':
    main()

import sys,re,glob,collections,json
def mod10(t):
    d=[int(c) for c in t[:-1]][::-1]; s=sum(v*3 if i%2==0 else v for i,v in enumerate(d)); return (10-s%10)%10==int(t[-1])
conf=set()
for f in glob.glob('**/confirmed_numbers.csv',recursive=True):
    for l in open(f): 
        x=l.split(',')[0].strip()
        if x.isdigit(): conf.add(x)
rows=collections.defaultdict(list)
for l in open('survey.tsv',errors='ignore'):
    p=l.rstrip('\n').split('\t')
    if len(p)<5: continue
    f,src,kind,box,text=p[0],p[1],p[2],p[3],p[4]
    rows[f].append((src,kind,box,text))
truth={}
for f,rs in rows.items():
    t=None;how=None
    for src,kind,box,text in rs:
        if src!='bar': continue
        m=re.search(r'(9[1-5]\d{20}(?:\d{4})?)$',text.replace('|',''))
        if m and mod10(m.group(1)): t=m.group(1);how='barcode';break
    if not t:
        for src,kind,box,text in rs:
            if src=='bar': continue
            d=re.sub(r'\D','',text)
            for L in (22,26):
                for i in range(len(d)-L+1):
                    s=d[i:i+L]
                    if s[:2] in('91','92','93','94','95') and mod10(s) and (s in conf or True): t=s;how='printed' if s not in conf else 'printed+confirmed';break
                if t:break
            if t:break
    if not t:
        # fuzzy: printed digits mostly matching a confirmed number
        alld=' '.join(re.sub(r'[^\d ]','',x[3]) for x in rs if x[0]!='bar')
        dd=re.sub(r'\D','',alld)
        best=None
        for c in conf:
            if c[:8] in dd or c[-10:] in dd: best=c;break
        if best: t=best;how='confirmed-fuzzy'
    truth[f]=(t,how)
json.dump(truth,open('survey_truth.json','w'))
c=collections.Counter((v[0] or 'none')[:2] if v[0] else 'none' for v in truth.values())
print(c); print(collections.Counter(v[1] for v in truth.values()))

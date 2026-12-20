// browser test of the review page's marking safety (fake db). usage: node t.js <review dir>
const {chromium}=require('playwright');const http=require('http');const fs=require('fs');const path=require('path');
const dir=process.argv[2];
const srv=http.createServer((q,r)=>{const f=path.join(dir,decodeURIComponent(q.url.split('?')[0]).replace(/^\//,'')||'index.html');
  fs.readFile(f,(e,d)=>{if(e){r.writeHead(404);r.end()}else{r.writeHead(200,{'content-type':f.endsWith('.json')?'application/json':'text/html'});r.end(d)}})}).listen(0);
(async()=>{
  const port=srv.address().port;const b=await chromium.launch();const out=[];let bad=0;
  const check=(name,ok,info)=>{out.push((ok?'ok   ':'FAIL ')+name+(info?' '+info:''));if(!ok)bad++};
  async function open(opts){
    const pg=await b.newPage();
    await pg.addInitScript(o=>{
      const store=o.store||{};window.__store=store;window.__fail=o.fail||0;window.__delay=o.delay||0;const subs=[];
      const snapOf=()=>({docs:Object.keys(store).filter(k=>k.startsWith('marks/')).map(k=>({id:k.slice(6),data:()=>store[k]})),metadata:{fromCache:false}});
      const fire=()=>subs.forEach(f=>f(snapOf()));window.__fire=fire;
      const db={doc:p=>({get:async()=>({exists:p in store,data:()=>store[p]}),set:async v=>{if(window.__fail>0){window.__fail--;throw {code:'unavailable'}}store[p]=JSON.parse(JSON.stringify(v));setTimeout(fire,0)}}),
        collection:n=>({onSnapshot:(f,e)=>{if(n==='marks'){subs.push(f);setTimeout(()=>f(snapOf()),window.__delay)}else setTimeout(()=>f({docs:[],metadata:{fromCache:false}}),0);return()=>{}}})};
      window.claude={use:async()=>db};
    },opts);
    await pg.goto('http://127.0.0.1:'+port+'/index.html');await pg.waitForFunction(()=>window.__lrTest&&(window.__lrTest.visible.length>0||window.__lrTest.archN>0),null,{timeout:60000});
    // an emptied page (after a shipped training) has no Unconfirmed entry: test on the Current Model list instead
    if(!(await pg.evaluate(()=>window.__lrTest.visible.length))){await pg.selectOption('#state','cm');await pg.waitForFunction(()=>window.__lrTest.visible.length>0,null,{timeout:60000})}
    return pg}
  // pick the first visible entry
  const first=async pg=>pg.evaluate(()=>{const T=window.__lrTest;const u=T.visible[0];const c=T.byFile.get(u);return {u,t:String(c.t),k:c.p+'_'+c.s}});
  // 1. a mark before the saved marks arrived changes nothing
  let pg=await open({delay:3000,store:{}});let f=await first(pg);
  await pg.evaluate(u=>{const T=window.__lrTest;T.sel.add(u);T.apply('g')},f.u);
  check('mark before the saved marks loaded is refused',await pg.evaluate(()=>Object.keys(window.__store).length===0&&window.__lrTest.pending.size===0));await pg.close();
  // 2. other keys of the same label survive a mark (server has marks this page never saw)
  pg=await open({});f=await first(pg);await pg.waitForFunction(()=>window.__lrTest.loaded);
  await pg.evaluate(t=>{window.__store['marks/'+t]={m:{'99_zz':'r','98_zz':'x'}}},f.t);
  await pg.evaluate(u=>{const T=window.__lrTest;T.sel.add(u);T.apply('g')},f.u);await pg.waitForTimeout(300);
  let m=await pg.evaluate(t=>window.__store['marks/'+t].m,f.t);
  check('other marks of the label survive',m['99_zz']==='r'&&m['98_zz']==='x'&&m[f.k]==='g',JSON.stringify(m));
  // 3. Ctrl+R / Ctrl+C / Meta+R mark nothing; plain R marks
  await pg.evaluate(()=>{const T=window.__lrTest;T.sel.add(T.visible[0])});
  const before=JSON.stringify(await pg.evaluate(()=>window.__store));
  for(const k of ['Control+c','Control+x','Alt+g'])await pg.keyboard.press(k);await pg.waitForTimeout(200);
  check('Ctrl / Alt key combinations write nothing',before===JSON.stringify(await pg.evaluate(()=>window.__store)));
  await pg.keyboard.press('r');await pg.waitForTimeout(300);
  check('plain R marks Red',Object.values(await pg.evaluate(()=>window.__store)).some(d=>Object.values(d.m).includes('r')));await pg.close();
  // 4. a failed save shows NOT SAVED and is stored on the retry
  pg=await open({fail:1});f=await first(pg);await pg.waitForFunction(()=>window.__lrTest.loaded);
  await pg.evaluate(u=>{const T=window.__lrTest;T.sel.add(u);T.apply('g')},f.u);await pg.waitForTimeout(400);
  check('failed save shows the NOT SAVED line',await pg.evaluate(()=>document.getElementById('unsaved').style.display==='block'&&window.__lrTest.pending.size===1));
  await pg.waitForTimeout(5600);
  check('failed save is stored on the retry and the line clears',await pg.evaluate(a=>!!window.__store['marks/'+a.t]&&window.__store['marks/'+a.t].m[a.k]==='g'&&document.getElementById('unsaved').style.display==='none',f));
  // 5. rapid marks on one label end in one correct document; unknown mark values count as Unconfirmed
  const many=await pg.evaluate(()=>{const T=window.__lrTest;const t=String(T.byFile.get(T.visible[0]).t);const us=T.visible.filter(u=>String(T.byFile.get(u).t)===t).slice(0,6);
    us.forEach((u,i)=>{T.sel.clear();T.sel.add(u);T.apply(i%2?'r':'g')});return {t,keys:us.map((u,i)=>[T.byFile.get(u).p+'_'+T.byFile.get(u).s,i%2?'r':'g'])}});
  await pg.waitForTimeout(800);m=await pg.evaluate(t=>window.__store['marks/'+t].m,many.t);
  check('rapid marks on one label all stored',many.keys.every(([k,v])=>m[k]===v),many.keys.length+' marks');
  await pg.close();
  // 6. the archive (Current Model / Current Test): counts, the lock, Clear never leaves an approved entry without its green mark
  if(fs.existsSync(path.join(dir,'archive.json'))){
    const arch=JSON.parse(fs.readFileSync(path.join(dir,'archive.json')));const cnt=(k,a)=>arch.filter(e=>e.k===k&&e.a===a).length;
    pg=await open({});await pg.waitForFunction(()=>window.__lrTest.loaded&&window.__lrTest.archN>=0,null,{timeout:60000});
    const shown=async(k,st)=>{await pg.selectOption('#filter',k);await pg.selectOption('#state',st);let n=await pg.locator('.t').count();
      while(await pg.locator('#more').count()){await pg.click('#more');n=await pg.locator('.t').count()}return n};
    check('Current Model shows the archive\'s model entries',await shown('usps','cm')===cnt('usps','m'),cnt('usps','m')+' USPS');
    check('Current Test shows the archive\'s test entries',await shown('exam','ct')===cnt('exam','t'),cnt('exam','t')+' exam');
    check('Current Test shows the held-out test packages (USPS)',await shown('usps','ct')===arch.filter(e=>e.k==='usps'&&(e.e===1||e.a==='t')).length,arch.filter(e=>e.k==='usps'&&(e.e===1||e.a==='t')).length+' USPS');
    check('no archive entry is Unconfirmed',await shown('usps','un')===JSON.parse(fs.readFileSync(path.join(dir,'crops.json'))).filter(e=>e.k==='usps').length);
    await pg.selectOption('#filter','usps');await pg.selectOption('#state','cm');
    const e=await pg.evaluate(()=>{const T=window.__lrTest;const u=T.visible[0];const c=T.byFile.get(u);return {u,t:String(c.t),k:c.p+'_'+c.s}});
    await pg.evaluate(u=>{const T=window.__lrTest;T.sel.clear();T.sel.add(u)},e.u);await pg.click('#br');await pg.waitForTimeout(300);
    check('Current Model: Red is stored at once (no lock)',(await pg.evaluate(a=>(window.__store['marks/'+a.t]||{m:{}}).m[a.k],e))==='r'&&!(await pg.$('#bu')));
    await pg.selectOption('#state','red');await pg.evaluate(u=>{const T=window.__lrTest;T.sel.clear();T.sel.add(u);T.apply(null)},e.u);await pg.waitForTimeout(300);
    check('Clear on an archive entry stores green, not an empty mark',(await pg.evaluate(a=>window.__store['marks/'+a.t].m[a.k],e))==='g');
    await pg.close();
  }
  // 7. a mark never moves the list (owner, Dec 20: marking Red in Current Model jumped the page): the marked tile stays in place, coloured,
  //    until a filter changes; a change from elsewhere keeps the place too. Every status list that has entries.
  for(const st of ['cm','ct','un','ok']){
    const pg=await open({});await pg.waitForFunction(()=>window.__lrTest.loaded);
    let kind=null;for(const k of ['usps','exam','ups','stk']){await pg.selectOption('#filter',k);await pg.selectOption('#state',st);await pg.waitForTimeout(100);if((await pg.locator('.t').count())>=40){kind=k;break}}
    if(!kind){await pg.close();continue}
    const n0=await pg.locator('.t').count();
    const tgt=await pg.evaluate(()=>{const ts=[...document.querySelectorAll('#list .t')];const el=ts[Math.floor(ts.length/2)];el.scrollIntoView({block:'center'});return el.dataset.f});
    await pg.waitForTimeout(100);
    const top0=await pg.evaluate(u=>document.querySelector('.t[data-f="'+CSS.escape(u)+'"]').getBoundingClientRect().top,tgt);
    for(const key of ['r','x','g']){
      await pg.evaluate(u=>{const T=window.__lrTest;T.sel.clear();T.sel.add(u)},tgt);await pg.keyboard.press(key);await pg.waitForTimeout(250);
      const r=await pg.evaluate(u=>{const el=document.querySelector('.t[data-f="'+CSS.escape(u)+'"]');return el?{top:el.getBoundingClientRect().top,n:document.querySelectorAll('.t').length}:null},tgt);
      check('mark '+key.toUpperCase()+' in '+kind+'/'+st+': list does not move',!!r&&Math.abs(r.top-top0)<2&&r.n===n0,r?'moved '+Math.round(r.top-top0)+' px, '+(r.n-n0)+' tiles':'tile gone');
    }
    await pg.evaluate(()=>{const s=window.__store;const k=Object.keys(s).find(k=>k.startsWith('marks/'));const T=window.__lrTest;const c=T.crops.find(c=>!c.a&&!('marks/'+c.t in s))||T.crops[0];s['marks/'+c.t]={m:{[c.p+'_'+c.s]:'g'}};window.__fire()});
    await pg.waitForTimeout(250);
    const r2=await pg.evaluate(u=>{const el=document.querySelector('.t[data-f="'+CSS.escape(u)+'"]');return el?el.getBoundingClientRect().top:null},tgt);
    check('mark from elsewhere in '+kind+'/'+st+': place kept',r2!==null&&Math.abs(r2-top0)<2,r2===null?'tile gone':'moved '+Math.round(r2-top0)+' px');
    await pg.close();
  }
  // 6. the other controls (review page audit, Dec 20): X key, Clear key, Select Mode, Deselect, typed correction, phone width
  {
    const pg=await open({});await pg.waitForFunction(()=>window.__lrTest.loaded);
    const g=async()=>pg.evaluate(()=>{const T=window.__lrTest;const u=T.visible[0];const c=T.byFile.get(u);return {u,t:String(c.t),k:c.p+'_'+c.s,arch:!!c.a}});
    const val=async e=>pg.evaluate(a=>((window.__store['marks/'+a.t]||{}).m||{})[a.k],e);
    let e=await g();await pg.evaluate(u=>{const T=window.__lrTest;T.sel.clear();T.sel.add(u)},e.u);await pg.keyboard.press('x');await pg.waitForTimeout(300);
    check('X key marks Super Red',(await val(e))==='x');
    const sx='x';
    await pg.selectOption('#state',sx);await pg.waitForTimeout(200);
    check('Super Red list shows the marked one',await pg.evaluate(u=>window.__lrTest.visible.includes(u),e.u),'state '+sx);
    await pg.evaluate(u=>{const T=window.__lrTest;T.sel.clear();T.sel.add(u)},e.u);await pg.keyboard.press('c');await pg.waitForTimeout(300);
    check('C key clears the mark',(await val(e))===(e.arch?'g':undefined));
    await pg.selectOption('#state',e.arch?'cm':'un');await pg.waitForTimeout(200);
    await pg.click('#bm');const tiles=await pg.$$('.tiles .t');await tiles[0].click();await tiles[1].click();
    check('Select Mode: two taps select two',await pg.evaluate(()=>window.__lrTest.sel.size===2));
    await pg.click('#bn');check('Deselect empties the selection',await pg.evaluate(()=>window.__lrTest.sel.size===0));await pg.click('#bm');
    e=await g();await pg.evaluate(()=>window.__lrTest.ovShow(0));await pg.fill('#fixv','b');await pg.click('#fixs');await pg.waitForTimeout(300);
    check('typed correction: a letter on a USPS digit is refused',(await pg.evaluate(a=>((window.__store['marks/'+a.t]||{}).m||{})[a.k+'!'],e))===undefined);
    await pg.fill('#fixv','7');await pg.click('#fixs');await pg.waitForTimeout(300);
    check('typed correction is stored',(await pg.evaluate(a=>((window.__store['marks/'+a.t]||{}).m||{})[a.k+'!'],e))==='7');
    await pg.close();
    const ctx=await b.newContext({viewport:{width:390,height:800},hasTouch:true,isMobile:true});const ph=await ctx.newPage();
    await ph.addInitScript(()=>{const store={};window.__store=store;const subs=[];const snapOf=()=>({docs:Object.keys(store).filter(k=>k.startsWith('marks/')).map(k=>({id:k.slice(6),data:()=>store[k]})),metadata:{fromCache:false}});
      const db={doc:p=>({get:async()=>({exists:p in store,data:()=>store[p]}),set:async v=>{store[p]=JSON.parse(JSON.stringify(v));setTimeout(()=>subs.forEach(f=>f(snapOf())),0)}}),
        collection:n=>({onSnapshot:f=>{if(n==='marks'){subs.push(f);setTimeout(()=>f(snapOf()),0)}else setTimeout(()=>f({docs:[],metadata:{fromCache:false}}),0);return()=>{}}})};window.claude={use:async()=>db}});
    await ph.goto('http://127.0.0.1:'+port+'/index.html');await ph.waitForFunction(()=>window.__lrTest&&window.__lrTest.loaded&&(window.__lrTest.visible.length>0||window.__lrTest.archN>0),null,{timeout:60000});
    if(!(await ph.evaluate(()=>window.__lrTest.visible.length))){await ph.selectOption('#state','cm');await ph.waitForFunction(()=>window.__lrTest.visible.length>0)}
    const pe=await ph.evaluate(()=>{const T=window.__lrTest;const u=T.visible[0];const c=T.byFile.get(u);return {u,t:String(c.t),k:c.p+'_'+c.s}});
    await ph.tap('#bm');await (await ph.$('.tiles .t')).tap();await ph.tap('#bx');await ph.waitForTimeout(400);
    check('phone width: tap + Super Red button stores the mark',(await ph.evaluate(a=>((window.__store['marks/'+a.t]||{}).m||{})[a.k],pe))==='x');
    check('phone width: no sideways scroll',await ph.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth+1));
    await ctx.close();
  }
  console.log(out.join('\n'));console.log(bad?'PAGE TEST: '+bad+' FAILED':'PAGE TEST: all passed');await b.close();srv.close();process.exit(bad?1:0)
})();

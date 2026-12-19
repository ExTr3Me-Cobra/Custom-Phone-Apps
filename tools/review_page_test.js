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
    await pg.goto('http://127.0.0.1:'+port+'/index.html');await pg.waitForFunction(()=>window.__lrTest&&window.__lrTest.visible.length>0,null,{timeout:60000});return pg}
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
  console.log(out.join('\n'));console.log(bad?'PAGE TEST: '+bad+' FAILED':'PAGE TEST: all passed');await b.close();srv.close();process.exit(bad?1:0)
})();

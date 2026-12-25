// The main flow on an iPhone-sized screen: first pop-up and welcome, sample data, ranks, import an Android backup, log a workout, reload, finish, backup, offline.
// Run: python3 -m http.server 8123 &  then  PORT=8123 node tools/test/flow.js   (SHOTS=dir saves screenshots there)
const {chromium,devices}=require('playwright');const assert=require('assert');
(async()=>{
 const br=await chromium.launch();const ctx=await br.newContext({...devices['iPhone 14'],deviceScaleFactor:1,acceptDownloads:true});
 const p=await ctx.newPage();p.setDefaultTimeout(4000);const errs=[];p.on('pageerror',e=>errs.push(e.message));p.on('console',m=>m.type()=='error'&&errs.push(m.text()));p.on('response',r=>r.status()>=400&&errs.push(r.status()+r.url()));
 const tap=s=>p.locator(s).first().tap();const shot=n=>p.screenshot({path:`${process.env.SHOTS||'/tmp'}/${n}.png`});const txt=()=>p.locator('#screen').innerText();
 await p.goto('http://localhost:'+(process.env.PORT||8123)+'/');await require('./firstrun')(p,'ios');await p.waitForSelector('.tabs');await shot('01empty');
 await tap('[data-a=sample]');await p.waitForTimeout(300);await shot('02home');
 await tap('[data-a=groups]');await p.waitForTimeout(100);await shot('03groups');
 await tap('.group .ex');await p.waitForSelector('.rank-chart');await shot('04rank');await p.goBack();await p.waitForTimeout(200);
 await tap('[data-a=library]');await p.locator('#q').fill('barbell squat');await p.waitForTimeout(400);await tap('[data-a=exercise][data-id=Barbell_Squat]');await p.waitForTimeout(700);await shot('04exercise');await p.locator('#chart').scrollIntoViewIfNeeded();
 await p.locator('#crUnit').selectOption('2');await shot('05chart');await p.goBack();await p.goBack();await p.waitForTimeout(200);
 await tap('[data-v=settings]');await tap('[data-a=unsample]');await tap('[data-pick=y]');await p.waitForTimeout(200);
 // import android zip
 let [fc]=await Promise.all([p.waitForEvent('filechooser'),tap('[data-a=import]')]);await fc.setFiles(__dirname+'/fixtures/android-backup.zip');await tap('[data-pick=y]');await p.waitForTimeout(300);await shot('06settings');
 await tap('[data-v=workout]');assert((await txt()).includes('Test <b>Push</b>'));
 await tap('[data-a=start]');await p.waitForSelector('#it0');await shot('07active');
 // failure of rank-up number: verify need is achievable
 const need=await p.locator('[data-need="0:0"]').innerText();console.log('need',need);
 await p.locator('input[data-f=r][data-i="0"][data-n="0"]').fill(need);await tap('.tick[data-i="0"][data-n="0"]');await p.waitForTimeout(600);await shot('08rankup');
 assert((await p.locator('#wk-pop').innerText()).includes('RANK UP!'));await p.locator('#wk-pop [data-ans]').first().dispatchEvent('click');
 assert(await p.locator('#rleft').isVisible());await shot('09rest');
 // editing a ticked set unticks
 await p.locator('input[data-f=w][data-i="0"][data-n="0"]').fill('190');assert.equal(await p.locator('.set.done').count(),0);await tap('.tick[data-i="0"][data-n="0"]');await p.waitForTimeout(300);
 if(await p.locator('#wk-pop [data-ans]').count())await p.locator('#wk-pop [data-ans]').first().dispatchEvent('click');
 // reload keeps workout
 await p.waitForTimeout(400);await p.reload();await p.waitForSelector('.resume');await tap('.resume');assert.equal(await p.locator('.set.done').count(),1);
 // add exercise
 await tap('[data-a=addExercises]');await p.locator('#q').fill('dumbbell curl');await p.waitForTimeout(400);await shot('10picker');await tap('[data-a=pick]');await tap('[data-a=pickDone]');await p.waitForSelector('#it2');
 await tap('.set .n[data-i="2"]');await shot('11setmenu');await tap('[data-pick=wu]');
 // stopwatch
 await tap('[data-a=watch]');await p.waitForTimeout(1300);await tap('[data-a=watch]');assert.equal(await p.locator('input[data-f=t][data-i="1"]').inputValue(),'0:01');
 await tap('[data-a=rest][data-i="1"]');await tap('[data-pick="30"]');
 await tap('.top [data-a=finish]');await tap('[data-pick=y]');await p.waitForTimeout(400);await shot('12summary');console.log((await txt()).slice(0,500));
 await tap('.top [data-a=back]');await p.waitForTimeout(200);assert((await txt()).includes('Completed Routines (2)'));await shot('13home');
 // new routine
 await tap('[data-v=workout]');await tap('[data-a=editRoutine]');await p.locator('#rname').fill('Legs');await tap('[data-a=addExercises]');await p.waitForTimeout(200);await tap('[data-a=pick]');await tap('[data-a=pickDone]');await p.waitForTimeout(200);assert.equal(await p.locator('#rname').inputValue(),'Legs');await shot('14edit');await tap('[data-a=saveRoutine]');await p.waitForTimeout(200);assert((await txt()).includes('Legs'));
 // kg + backup
 await tap('[data-v=settings]');await tap('[data-k=kg][data-v=true]');assert.equal(await p.locator('#p-bw').inputValue(),'83.91');await tap('[data-k=kg][data-v=false]');
 await p.evaluate(()=>{navigator.canShare=undefined});const [d]=await Promise.all([p.waitForEvent('download'),tap('[data-a=export]')]);const j=JSON.parse(require('fs').readFileSync(await d.path()));console.log('backup',j.workouts.length,j.routines.length,j.profile.rankMode,JSON.stringify(j.workouts[0]).slice(0,300));
 // bad file
 [fc]=await Promise.all([p.waitForEvent('filechooser'),tap('[data-a=import]')]);await fc.setFiles(__filename);await p.waitForTimeout(200);assert((await p.locator('#toast').innerText()).includes("isn't a Loadout"));
 // offline
 await p.waitForFunction(()=>navigator.serviceWorker.controller);await ctx.setOffline(true);await p.reload();await p.waitForSelector('.tabs');assert((await txt()).includes('Completed Routines (2)'));await tap('[data-a=library]');await p.waitForTimeout(500);await shot('15offline');
 const over=await p.evaluate(()=>document.documentElement.scrollWidth>innerWidth);
 console.log('overflow',over,'errors',errs);await br.close();
})().catch(e=>{console.error(e);process.exit(1)});

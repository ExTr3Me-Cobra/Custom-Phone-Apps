// The workout feature end to end on an iPhone-sized screen: routines (menu, reorder, editor), a workout in progress (prefill,
// ticking, typo check, warm-up check, pause, duration, notes, cable chips, stopwatch boxes, reload), summary, a finished
// routine (edit, delete), discarding, the history lists, and both phone kinds.
// Run: python3 -m http.server 8201 &  then  PORT=8201 node tools/test/workout.js   (SHOTS=dir saves screenshots there)
const { chromium, devices } = require('playwright'); const assert = require('assert');
(async () => {
  const br = await chromium.launch(), ctx = await br.newContext({ ...devices['iPhone 14'], deviceScaleFactor: 1 });
  const p = await ctx.newPage(); p.setDefaultTimeout(4000);
  const errs = []; p.on('pageerror', e => errs.push(e.message)); p.on('console', m => m.type() === 'error' && errs.push(m.text())); p.on('response', r => r.status() >= 400 && errs.push(r.status() + r.url()));
  const tap = s => p.locator(s).first().tap(), shot = n => process.env.SHOTS && p.screenshot({ path: `${process.env.SHOTS}/w-${n}.png` });
  const txt = (s = '#screen') => p.locator(s).first().innerText(), wait = ms => p.waitForTimeout(ms);
  const db = f => p.evaluate(`import('/js/core.js').then(({ DB }) => (${f})(DB))`);
  const ui = f => p.evaluate(`import('/js/ui.js').then(u => (${f})(u))`);
  const cdp = await ctx.newCDPSession(p);
  /** Hold a finger on [sel] for [ms], drag it by [dy], let go. */
  const holdDrag = async (sel, ms, dy) => {
    const b = await p.locator(sel).first().boundingBox(), x = b.x + b.width / 2, y = b.y + 12, t = (type, yy) => cdp.send('Input.dispatchTouchEvent', { type, touchPoints: type === 'touchEnd' ? [] : [{ x, y: yy }] });
    await t('touchStart', y); await wait(ms); for (let k = 1; k <= 6; k++) { await t('touchMove', y + dy * k / 6); await wait(20); } await shot('drag'); await t('touchEnd'); await wait(450);
  };
  const fill = (f, i, n, v) => p.locator(`input[data-f=${f}][data-i="${i}"][data-n="${n}"]`).fill(v);
  const val = (f, i, n) => p.locator(`input[data-f=${f}][data-i="${i}"][data-n="${n}"]`).inputValue();
  /** Answers the pop-up on show (its buttons pulse, so they're clicked directly). */
  const ans = (a = '') => p.locator(`#wk-pop [data-ans${a && `=${a}`}]`).first().dispatchEvent('click');
  const clearPops = async () => { while (await p.locator('#wk-pop [data-ans]').count()) { await ans(); await wait(50); } };
  const tick = (i, n) => tap(`.tick[data-i="${i}"][data-n="${n}"]`);

  await p.goto(`http://localhost:${process.env.PORT || 8201}/`); await require('./firstrun')(p, 'ios'); await p.waitForSelector('.tabs');
  await tap('[data-a=sample]'); await wait(300);
  await ui('u => u.setPlatform("ios")');

  // ---- Workout tab: routines, menu, reorder ----
  await tap('[data-v=workout]'); await shot('tab');
  let t = await txt(); assert(t.includes('Quick Start') && t.includes('Routines (3)') && t.includes('Tip: hold a routine and drag to reorder.'));
  await tap('[data-a=routineMenu]'); assert((await txt('#sheet')).includes('Duplicate')); await tap('[data-pick=copy]'); await wait(150);
  assert((await txt()).includes('Push (copy)') && (await txt()).includes('Routines (4)'));
  await p.reload(); await p.waitForSelector('.tabs'); await tap('[data-v=workout]'); assert((await txt()).includes('Push (copy)'));
  await p.locator('[data-a=routineMenu]').nth(3).tap(); await tap('[data-pick=del]');
  assert.equal(await txt('#sheet p'), 'Delete "Push (copy)"? Your logged routines stay. It goes to the Recycle Bin (Settings) for 30 days.');
  await tap('[data-pick=y]'); await wait(150); assert.equal(await db('d => d.routines.length'), 3); assert.equal(await db('d => d.bin[0].kind + d.bin[0].label'), 'routinePush (copy)');
  await holdDrag('.wk-rt', 650, 130); assert.deepEqual(await db('d => d.routines.map(r => r.name)'), ['Pull', 'Legs', 'Push']);
  assert.equal(await p.locator('.top b').innerText(), 'Workout');   // letting go didn't open the routine
  await holdDrag('.wk-rt >> nth=2', 650, -130); assert.deepEqual(await db('d => d.routines.map(r => r.name)'), ['Push', 'Pull', 'Legs']);

  // ---- Routine editor ----
  await tap('[data-a=editRoutine]'); await tap('[data-a=saveRoutine]'); assert((await txt()).includes('Give the routine a name.'));
  await p.locator('#rname').fill('Mix'); await tap('[data-a=saveRoutine]'); assert((await txt()).includes('Add at least one exercise.'));
  await tap('[data-a=addExercises]'); for (const [q, id] of [['cable crossover', 'Cable_Crossover'], ['plank', 'Plank'], ['farmer', 'Farmers_Walk']]) { await p.locator('#q').fill(q); await wait(350); await tap(`[data-a=pick][data-id=${id}]`); }
  await tap('[data-a=pickDone]'); await p.waitForSelector('#rname'); assert.equal(await p.locator('#rname').inputValue(), 'Mix');
  assert((await txt()).includes("Tip: hold an exercise's name and drag to reorder."));
  await fill('w', 0, 0, '20'); await fill('r', 0, 0, '12'); await fill('t', 1, 0, '130'); assert.equal(await val('t', 1, 0), '1:30');
  await tap('.n[data-i="0"][data-n="0"]'); t = await txt('#sheet'); assert(t.includes('Warm-up set') && t.includes('Failure set') && t.includes('Delete set')); await tap('[data-pick=wu]');
  await tap('.n[data-i="0"][data-n="2"]'); await tap('[data-pick=f]'); assert.equal(await p.locator('input[data-f=r][data-i="0"][data-n="2"]').getAttribute('placeholder'), 'max');
  await tap('[data-a=addSet][data-i="0"]'); assert.equal(await p.locator('.set .n[data-i="0"]').count(), 4);
  await tap('[data-a=delSet][data-i="0"][data-n="3"]'); assert.equal(await p.locator('.set .n[data-i="0"]').count(), 3);
  await tap('[data-a=rest][data-i="0"]'); assert((await txt('#sheet')).includes('Rest Timer') && (await p.locator('#sheet [data-pick]').count()) === 19); await tap('[data-pick="45"]');
  await tap('[data-a=pulley]'); assert((await txt()).includes('Pulley 2:1')); assert.equal(await db('d => d.profile.pul.Cable_Crossover'), 2);
  await tap('[data-a=stacks][data-v="1"]'); assert.equal(await db('d => d.profile.stk.Cable_Crossover'), 1);
  await p.locator('textarea[data-note="0"]').fill('squeeze'); await shot('edit');
  await p.locator('.scroll').evaluate(e => { e.scrollTop = 0; }); await holdDrag('.exhead[data-drag="edit:0"]', 650, 70); assert.equal(await db('d => d.routines.length'), 3);   // nothing saved until Save
  await tap('[data-a=itemMenu][data-i="0"]'); t = await txt('#sheet'); assert(t.includes('Move down') && t.includes('Replace exercise') && t.includes('Remove')); await tap('[data-pick=""]');
  await tap('[data-a=saveRoutine]'); await wait(200);
  const mix = await db('d => d.routines[3]'); assert.deepEqual(mix.items.map(i => i.ex), ['Plank', 'Cable_Crossover', 'Farmers_Walk']);
  assert.deepEqual(mix.items[1].sets[0], { f: false, w: 20, r: 12, wu: true }); assert(mix.items[1].sets[2].f && mix.items[1].rest === 45 && mix.items[1].note === 'squeeze' && mix.items[0].sets[0].t === 90 && !('isNew' in mix));
  await p.locator('.wk-rt').nth(3).tap({ position: { x: 20, y: 12 } }); await wait(150); await shot('routine'); t = await txt(); assert(t.includes('Mix') && t.includes('Rest Timer: 45s') && t.includes('squeeze') && t.includes('1:30'));
  await p.goBack(); await wait(150);

  // ---- The workout in progress ----
  await tap('[data-a=start][data-id=sample-r0]'); await p.waitForSelector('#it0'); await shot('active');
  assert.equal(await p.locator('.wk-bar [data-a=back]').count(), 1);                       // an iPhone has no back button of its own
  const prev = await db('d => d.workouts.find(w => w.name === "Push").items[0].sets'), a0 = await db('d => d.active.items[0].sets');
  assert.deepEqual(a0.map(s => [s.w, s.r, s.x]), prev.map(s => [s.w, s.r, false]));       // each set starts with last time's numbers
  assert((await txt('#it0')).includes('RANK UP') && (await txt('#it0')).includes('PREVIOUS'));
  // Tapping into a box empties it; typing nothing puts the number back.
  await p.locator('input[data-f=w][data-i="0"][data-n="0"]').focus(); assert.equal(await val('w', 0, 0), ''); await p.locator('input[data-f=r][data-i="0"][data-n="1"]').focus(); assert.equal(await val('w', 0, 0), String(prev[0].w));
  // Typo check: No unticks and stops the rest; Yes lets it count.
  await fill('w', 0, 0, '2000'); await tick(0, 0); t = await txt('#wk-pop'); await shot('sanity');
  assert(t.includes('Unusually high') && t.includes('2000 lbs has been detected as unusually high. Are you sure?') && t.includes('If this is just for fun'));
  assert(await p.locator('#rleft').isVisible()); await ans('n'); assert.equal(await p.locator('.set.done').count(), 0); assert.equal(await p.locator('#rleft').count(), 0);
  // Warm-up check: an easy first set, asked once the exercise's last set is ticked.
  await fill('w', 0, 0, '45'); await tick(0, 0); assert.equal(await p.locator('#wk-pop [data-ans]').count(), 0); await tick(0, 1);
  await clearPops();
  await fill('w', 0, 2, String(prev[2].w + 40)); await tick(0, 2); await wait(100); t = await txt('#wk-pop'); await shot('warmup');
  assert(t.includes('Warm-up detected?') && t.includes('This set is much easier than your working sets (an estimated max of') && t.includes('Was it a warm-up?') && t.includes('Set 1:') && t.includes('Yes, make it a warm-up'));
  await tap('#wk-pop [data-tog]'); assert(await p.locator('#wk-pop [data-ans=y]').isDisabled()); await tap('#wk-pop [data-tog]'); await ans('y'); await wait(100);
  await clearPops();
  assert.equal(await db('d => d.active.items[0].sets[0].wu'), true); assert.equal(await txt('.set .n[data-i="0"][data-n="0"]'), 'W'); assert.equal(await txt('.set .n[data-i="0"][data-n="1"]'), '1');
  assert.equal(await p.locator('#it0 .crown').count(), 1);
  // A new number on a ticked set unticks it; ticking with empty boxes takes last time's numbers.
  await fill('r', 0, 1, '3'); assert.equal(await p.locator('#it0 .set.done').count(), 2); await tick(0, 1); await wait(50);
  await tap('.prev[data-i="1"][data-n="0"]'); await tick(1, 0); await wait(50); assert.equal(await db('d => d.active.items[1].sets[0].x'), true);
  // Pause; ticking a set carries on. Duration can be changed.
  await tap('[data-a=pause]'); assert((await txt('#astats')).includes('Paused')); assert(await db('d => d.active.pz > 0')); await tick(1, 1); await wait(50); assert((await txt('#astats')).includes('Duration')); assert.equal(await db('d => d.active.pz'), undefined);
  await tap('[data-a=duration]'); await p.locator('[data-hms=m]').fill('10'); await p.locator('[data-hms=s]').fill('0'); await shot('duration'); await tap('[data-pick=y]'); await wait(300); assert(/^10:0\d$/.test(await txt('#clock')));
  // Notes are kept with the routine. Cable chips are saved per exercise.
  await p.locator('textarea[data-note="0"]').fill('pause at the bottom'); await wait(600); assert.equal(await db('d => d.routines[0].items[0].note'), 'pause at the bottom');
  assert((await txt('#it2')).includes('Pulley 1:1')); await tap('#it2 [data-a=pulley]'); assert.equal(await db('d => d.profile.pul.Triceps_Pushdown'), 2);
  for (let k = 0; k < 3; k++) await tap('#it2 [data-a=pulley]'); assert.equal(await db('d => d.profile.pul.Triceps_Pushdown'), undefined);
  // Set menu, add set, remove and move exercises, stopwatch in a timed set.
  await tap('[data-a=addSet][data-i="2"]'); assert.equal(await db('d => d.active.items[2].sets.length'), 4); await tap('.set .n[data-i="2"][data-n="3"]'); await tap('[data-pick=del]'); assert.equal(await db('d => d.active.items[2].sets.length'), 3);
  await tap('[data-a=addExercises]'); await p.locator('#q').fill('plank'); await wait(350); await tap('[data-a=pick][data-id=Plank]'); await tap('[data-a=pickDone]'); await p.waitForSelector('#it3');
  await tap('#it3 [data-a=watch]'); await wait(1500); assert(/^0:01$/.test(await val('t', 3, 0)));
  await holdDrag('.exhead[data-drag="active:3"]', 2150, -400); assert.deepEqual(await db('d => d.active.items.map(i => i.ex)'), ['Plank', 'Barbell_Bench_Press_-_Medium_Grip', 'Seated_Dumbbell_Press', 'Triceps_Pushdown']);
  await wait(300); assert(/^0:0[4-7]$/.test(await val('t', 0, 0)));                         // the stopwatch moved with its set
  await tap('#it0 [data-a=watch]'); assert(/^0:0[4-8]$/.test(await val('t', 0, 0))); await tick(0, 0); await wait(50); await shot('active2');
  await clearPops(); await tap('[data-a=bigMap]'); await shot('bigmap'); await tap('.wk-bigmap');
  // Reload: the workout, its ticks and the pause-free clock are all still there.
  await wait(400); await p.reload(); await p.waitForSelector('.resume'); await tap('.resume'); await p.waitForSelector('#it0');
  assert.equal(await p.locator('.set.done').count(), 6); assert(/^10:[01]\d$/.test(await txt('#clock')));
  // Android: its own back button leaves the workout, so the bar has none.
  await ui('u => { u.setPlatform("android"); u.redraw(); }'); assert.equal(await p.locator('.wk-bar [data-a=back]').count(), 0); await shot('active-android'); await ui('u => { u.setPlatform("ios"); u.redraw(); }');
  // Finish.
  await tap('.wk-bar [data-a=finish]'); assert.equal(await txt('#sheet p'), "Finish the routine? 6 sets not ticked off won't be saved."); await tap('[data-pick=y]'); await wait(300);
  await clearPops();
  await p.waitForSelector('.wk-sum'); await shot('summary'); t = await txt();
  assert(t.includes('How did you feel?') && t.includes('Muscles worked') && t.includes("Each muscle group's share of this routine's sets.") && t.includes('What improved') && t.includes('What got worse'));
  const done = await db('d => d.workouts[0]'); assert(done.name === 'Push' && done.items.length === 3 && done.items.every(i => i.sets.every(s => s.x)) && !('lt' in done) && !('idle' in done) && Math.abs(done.end - done.start - 600e3) < 30e3);
  assert.equal(await db('d => d.active'), null); assert.equal(await db('d => d.cheers.length'), 1);
  await tap('.wk-feel [data-v="4"]'); assert((await txt('.wk-feel')).includes('Felt good')); assert.equal(await db('d => d.workouts[0].feel'), 4);
  const cheer = await txt('.wk-sum h2'); await ui('u => u.redraw()'); assert.equal(await txt('.wk-sum h2'), cheer);
  await p.locator('.scroll').evaluate(e => { e.scrollTop = 900; }); await shot('summary2');
  await tap('.top [data-a=back]'); await wait(200);

  // ---- A finished routine: edit it, delete it ----
  await ui(`u => u.go('detail', { id: '${done.id}' })`); await wait(150); await shot('detail'); assert((await txt()).includes('Felt good'));
  await tap('[data-a=workoutMenu]'); t = await txt('#sheet'); assert(t.includes('Save as routine') && t.includes('Resume routine') && t.includes('Edit routine') && t.includes('Delete routine')); await tap('[data-pick=edit]');
  await p.waitForSelector('#it0'); assert((await txt('#astats')).includes('Paused')); await fill('r', 1, 1, '9'); await tick(1, 1); await wait(50);
  await clearPops();
  await tap('.wk-bar [data-a=discard]'); assert.equal(await txt('#sheet p'), "Stop editing? Your changes won't be saved; the routine stays as it was."); await tap('[data-pick=""]');
  await tap('.wk-bar [data-a=finish]'); await tap('[data-pick=y]'); await wait(300);
  await clearPops();
  const edited = await db('d => d.workouts[0]'); assert(edited.id === done.id && edited.start === done.start && edited.items[1].sets[1].r === 9 && edited.feel === 4 && !('eo' in edited));
  assert.equal(await p.locator('.top b').innerText(), 'Routine'); assert.equal(await db('d => d.workouts.length'), 28);
  await tap('[data-a=workoutMenu]'); await tap('[data-pick=del]'); assert.equal(await txt('#sheet p'), 'Delete this routine from your history? It goes to the Recycle Bin (Settings) for 30 days.'); await tap('[data-pick=y]'); await wait(200);
  assert.equal(await db('d => d.workouts.length'), 27); assert.equal(await db('d => d.bin[0].kind'), 'workout');
  assert(await ui('u => u.restoreFromBin(u.S && (window.x = 1) && 0)') === false);

  // ---- A weaker day: the lower rank only shows once the exercise's last set is ticked; un-ticking takes it back ----
  await tap('[data-v=workout]'); await tap('[data-a=start][data-id=sample-r0]'); await p.waitForSelector('#it0');
  for (const n of [0, 1, 2]) { await fill('w', 0, n, '120'); await tick(0, n); await wait(60); if (n < 2) assert.equal(await p.locator('#wk-pop [data-ans]').count(), 0); }
  t = await txt('#wk-pop'); await shot('rankdown'); assert(t.includes('RANK DOWN') && t.includes('Your best set from your latest routine is now lower than your old record.') && t.includes('Continue'));
  for (const n of [2, 1, 0]) { await p.locator(`.tick[data-i="0"][data-n="${n}"]`).dispatchEvent('click'); await wait(60); }
  assert.equal(await p.locator('#wk-pop [data-ans]').count(), 0); await tick(0, 0); await wait(60);
  await tap('.wk-bar [data-a=discard]'); await tap('[data-pick=y]'); await wait(200);

  // ---- Freestyle, then discard: ticked sets wait in the Recycle Bin and come back as a finished routine ----
  await tap('[data-v=workout]'); await tap('[data-a=freestyle]'); await p.locator('#q').fill('barbell curl'); await wait(350); await tap('[data-a=pick][data-id=Barbell_Curl]'); assert((await txt('#pickbar')).includes('Start routine (1)')); await tap('[data-a=pickDone]');
  await p.waitForSelector('#it0'); assert.equal(await p.locator('#it0 .set').count(), 3); await tick(0, 0); await wait(50);
  await clearPops();
  await tap('.scroll [data-a=discard]'); assert.equal(await txt('#sheet p'), "Throw away this routine? It won't be saved, but if you ticked any sets it waits in the Recycle Bin (Settings) for 30 days.");
  await tap('[data-pick=y]'); await wait(200); assert.equal(await db('d => d.active'), null); assert.equal(await db('d => d.bin[0].kind'), 'discarded'); assert.equal(await p.locator('.top b').innerText(), 'Workout');
  await db('d => 0'); await p.evaluate(`Promise.all([import('/js/core.js'), import('/js/ui.js')]).then(([c, u]) => u.restoreFromBin(c.DB.bin[0].id))`);
  const back = await db('d => d.workouts[0]'); assert(back.name === 'Routine' && back.end > back.start && back.items[0].sets.length === 1 && !('lt' in back)); assert.equal(await db('d => d.workouts.length'), 28);

  // ---- All Routines and one exercise's history ----
  await ui(`u => u.go('history')`); await wait(150); await shot('history'); t = await txt(); assert(t.includes('28 routines') && t.includes('Page 1 of 3') && t.includes('Sort: Newest'));
  assert.equal(await p.locator('.scroll [data-a=workout]').count(), 10);
  await p.locator('[data-a=histPage]').nth(1).tap(); assert((await txt()).includes('Page 2 of 3'));
  await tap('[data-a=histFilter]'); await tap('[data-a=histKind][data-v=rt]'); assert((await txt()).includes('1 routine') && (await txt()).includes('Filter (2 of 3)')); await shot('filter');
  await tap('[data-a=histKind][data-v=fs]'); assert((await txt()).includes('No routines match the filter.')); await tap('[data-a=histKind][data-v=rt]'); await tap('#sheet [data-pick]');
  await tap('[data-a=histSort]'); await tap('[data-pick=most]'); assert((await txt()).includes('Sort: Most volume') && (await txt()).includes('27 routines'));
  await p.goBack(); await wait(100);
  await ui(`u => u.go('exhistory', { id: 'Barbell_Curl' })`); await wait(150); await shot('exhistory'); t = await txt(); assert(t.includes('History: Barbell Curl') && t.includes('10 routines') && t.includes('lbs x'));
  await tap('.wk-ses'); await wait(150); assert.equal(await p.locator('.top b').innerText(), 'Routine');

  // ---- Nothing wider than a small phone ----
  await p.setViewportSize({ width: 360, height: 640 }); await ui(`u => u.home('workout')`); await wait(200); await tap('[data-a=start][data-id=sample-r0]'); await p.waitForSelector('#it0'); await shot('active360');
  const over = await p.evaluate(() => document.documentElement.scrollWidth > innerWidth || [...document.querySelectorAll('.set')].some(r => r.scrollWidth > r.clientWidth + 1));
  assert(!over, 'wider than the screen'); assert.deepEqual(errs, []);
  console.log('workout ok'); await br.close();
})().catch(e => { console.error(e); process.exit(1); });

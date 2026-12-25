// Gets a fresh browser past the first pop-up (Android or iPhone?) and the welcome, the way a new person would.
// Other tests: const firstRun = require('./firstrun'); await p.goto(url); await firstRun(p, 'ios');   then '.tabs' is there.
module.exports = async function firstRun(p, os = 'ios', { bw = '180', age = '30' } = {}) {
  const tap = s => p.locator(s).first().tap();
  await p.waitForSelector('#cover .pop');
  await tap(`[data-a=osPick][data-v=${os}]`); await tap('[data-a=osGo]');
  await p.waitForSelector('#cover .guide, #cover .wel');
  if (await p.locator('[data-a=guideDone]').count()) await tap('[data-a=guideDone]');   // iPhone in a browser tab: the Add to Home Screen guide
  await p.waitForSelector('#cover .wel');
  await tap('#welnext'); await tap('[data-a=welStart][data-v=false]'); await tap('#welnext');
  await p.locator('#p-bw').fill(bw); await p.locator('#p-age').fill(age);
  for (let i = 0; i < 4; i++) await tap('#welnext');
  await p.waitForFunction(() => !document.querySelector('#cover').innerHTML);
};

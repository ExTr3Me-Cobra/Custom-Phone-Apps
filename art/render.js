const { chromium } = require('playwright'); const fs = require('fs');
(async () => { const b = await chromium.launch(); 
  for (const [src, out, size, bg] of JSON.parse(process.argv[2])) {
    const p = await b.newPage({ viewport: { width: size, height: size } });
    await p.setContent(`<body style="margin:0;background:${bg}">` + fs.readFileSync(src, 'utf8').replace('width="1024" height="1024"', `width="${size}" height="${size}"`));
    await p.screenshot({ path: out, omitBackground: bg === 'transparent' }); }
  await b.close(); })();

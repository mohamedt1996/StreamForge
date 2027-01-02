import { chromium } from 'playwright'; import fs from 'fs';
const O='https://com.mohamedt.streamforge',src=fs.readFileSync('page.html','utf8');
const b=await chromium.launch({channel:'chrome'}); const pg=await b.newPage();
await pg.addInitScript(()=>{window.told=m=>{const o=JSON.parse(m);if(o.ids)window.ids=o.ids}});
await pg.route(O+'/**',r=>r.fulfill({contentType:'text/html',body:src.replace('LIST','UULVLA_DiR1FfKNvjuUpBHmylQ').replace('VIDEO','')}));await pg.goto(O+'/');
await pg.waitForFunction(()=>window.ids);
for(const id of (await pg.evaluate(()=>ids)).slice(0,8)){const r=await fetch('https://www.youtube.com/oembed?format=json&url='+encodeURIComponent('https://www.youtube.com/watch?v='+id));console.log('@@',id,r.status,(await r.text()).slice(0,90));}
await b.close();

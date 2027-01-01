import { chromium } from 'playwright';
const O='https://com.mohamedt.streamforge';
const html=(list)=>`<!doctype html><meta name="referrer" content="strict-origin-when-cross-origin"><body style="margin:0;background:#000"><div id=p></div><script>
window.log=[];
function onYouTubeIframeAPIReady(){window.p=new YT.Player('p',{width:960,height:540,playerVars:{playsinline:1,origin:'${O}',listType:'playlist',list:'${list}'},
events:{onReady:()=>{log.push('ready')},onStateChange:e=>log.push('state '+e.data),onError:e=>log.push('error '+e.data)}})}
</script><script src="https://www.youtube.com/iframe_api"></script>`;
const b=await chromium.launch({channel:'chrome'});
const cx=await b.newContext({viewport:{width:960,height:540}});
const ids={nasa:'LA_DiR1FfKNvjuUpBHmylQ',aj:'fiwzLy-8yKzIbsmZTzxDgw'};
const look=pg=>pg.evaluate(()=>({log:log.splice(0),n:(p.getPlaylist()||[]).length,first:(p.getPlaylist()||[]).slice(0,3),t:p.getVideoData?.().title,l:p.getVideoData?.().list}));
for(const [k,id] of Object.entries(ids)){
 const pg=await cx.newPage(); let cur='UULV'+id;
 await pg.route(O+'/**',r=>r.fulfill({contentType:'text/html',body:html(cur)}));
 await pg.goto(O+'/');await pg.waitForTimeout(6000);console.log('@@',k,'live opened first',JSON.stringify(await look(pg)));
 cur='UU'+id; await pg.goto(O+'/?2');await pg.waitForTimeout(6000);console.log('@@',k,'uploads',JSON.stringify(await look(pg)));
 await pg.evaluate(l=>p.cuePlaylist({listType:'playlist',list:l}),'UULV'+id);
 for(let i=0;i<4;i++){await pg.waitForTimeout(1500);console.log('@@',k,'cued live',JSON.stringify(await look(pg)));}
 await pg.evaluate(l=>p.cuePlaylist({listType:'playlist',list:l,index:0}),'UU'+id);
 await pg.waitForTimeout(3000);console.log('@@',k,'back',JSON.stringify(await look(pg)));
 await pg.close();
}
await b.close();

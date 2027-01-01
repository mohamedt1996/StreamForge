import { chromium } from 'playwright';
const O='https://com.mohamedt.streamforge';
const html=(vars,vid)=>`<!doctype html><meta name="referrer" content="strict-origin-when-cross-origin"><body style="margin:0;background:#000"><div id=p></div><script>
window.log=[];var n=0;
function onYouTubeIframeAPIReady(){window.p=new YT.Player('p',{width:960,height:540,${vid||''}playerVars:Object.assign({playsinline:1,origin:'${O}'},${JSON.stringify(vars)}),
events:{onReady:()=>{log.push('ready')},onStateChange:e=>log.push('state '+e.data),onError:e=>log.push('error '+e.data)}})}
</script><script src="https://www.youtube.com/iframe_api"></script>`;
const b=await chromium.launch({channel:'chrome',args:['--autoplay-policy=no-user-gesture-required']});
const cx=await b.newContext({viewport:{width:960,height:540}});
const AJ='UCfiwzLy-8yKzIbsmZTzxDgw',NASA='UCLA_DiR1FfKNvjuUpBHmylQ';
const cases={
 uploads:[{listType:'playlist',list:'UU'+NASA.slice(2)}],
 uu_user:[{listType:'user_uploads',list:'NASA'}],
 uu_handle:[{listType:'user_uploads',list:'@NASA'}],
 uu_handle2:[{listType:'user_uploads',list:'@aljazeera'}],
 uu_id:[{listType:'user_uploads',list:NASA}],
 pl_handle:[{listType:'playlist',list:'@NASA'}],
 live_list:[{listType:'playlist',list:'UULV'+AJ.slice(2)}],
 live_aj:[{channel:AJ,autoplay:1,mute:1},"videoId:'live_stream',"],
 live_none:[{channel:'UCX6OQ3DkcsbYNE6H8uQQuVA',autoplay:1,mute:1},"videoId:'live_stream',"],
};
for(const [k,[v,id]] of Object.entries(cases)){
 const pg=await cx.newPage();
 await pg.route(O+'/**',r=>r.fulfill({contentType:'text/html',body:html(v,id)}));
 await pg.goto(O+'/');await pg.waitForTimeout(9000);
 const r=await pg.evaluate(()=>{const t=f=>{try{return f()}catch(e){return 'ERR '+e.message}};return {log,list:t(()=>(p.getPlaylist()||[]).slice(0,6)),n:t(()=>(p.getPlaylist()||[]).length),data:t(()=>p.getVideoData()),url:t(()=>p.getVideoUrl()),dur:t(()=>p.getDuration()),src:document.querySelector('iframe')?.src}});
 const txt=await Promise.all(pg.frames().slice(1).map(f=>f.evaluate(()=>document.body.innerText.slice(0,400)).catch(()=>'')));
 console.log('@@',k,JSON.stringify(r),JSON.stringify(txt));
 await pg.screenshot({path:`/tmp/shots/${k}.png`});await pg.close();
}
for(const u of ['https://www.youtube.com/playlist?list=UU'+NASA.slice(2),'https://www.youtube.com/@NASA','https://www.youtube.com/channel/'+NASA,'https://www.youtube.com/playlist?list=UU'+AJ.slice(2)]){
 const r=await fetch('https://www.youtube.com/oembed?format=json&url='+encodeURIComponent(u));console.log('@@ oembed',u,r.status,(await r.text()).slice(0,600));
}
await b.close();

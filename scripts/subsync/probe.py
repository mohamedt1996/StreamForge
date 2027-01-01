# Which of these addresses of open films and their subtitles exist (for tests only).
import urllib.request,re,json
def head(u,n=300):
    r=urllib.request.Request(u,headers={'User-Agent':'subtitle-timing-test/1.0 (automated test)'})
    try:
        f=urllib.request.urlopen(r,timeout=40); b=f.read(n); print('OK ',f.headers.get('Content-Length'),u,'|',b[:90]); return f
    except Exception as e: print('NO ',u,e)
def ls(u,pat):
    try: t=urllib.request.urlopen(urllib.request.Request(u,headers={'User-Agent':'subtitle-timing-test/1.0 (automated test)'}),timeout=40).read().decode('utf8','replace'); print('DIR',u,sorted(set(re.findall(pat,t)))[:80])
    except Exception as e: print('NO ',u,e)
ls('https://download.blender.org/durian/movies/',r'href="([^"]+)"')
ls('https://download.blender.org/durian/',r'href="([^"]+)"')
ls('https://download.blender.org/demo/movies/',r'href="([^"]+)"')
ls('https://download.blender.org/demo/movies/ToS/',r'href="([^"]+)"')
ls('https://download.blender.org/demo/movies/ToS/subtitles/',r'href="([^"]+)"')
ls('https://download.blender.org/mango/movies/',r'href="([^"]+)"')
ls('https://download.blender.org/ED/',r'href="([^"]+)"')
ls('https://durian.blender.org/download/',r'href="([^"]+\.srt)"')
ls('https://mango.blender.org/download/',r'href="([^"]+\.srt)"')
ls('https://media.xiph.org/',r'href="([^"]+)"')
ls('https://media.xiph.org/mango/',r'href="([^"]+)"')
ls('https://media.xiph.org/sintel/',r'href="([^"]+)"')
ls('https://media.xiph.org/ED/',r'href="([^"]+)"')
head('https://raw.githubusercontent.com/videojs/video.js/main/docs/examples/elephantsdream/captions.ar.vtt')
for i in ['CosmosLaundromatFirstCycle','ElephantsDream','Sintel','Tears-of-Steel','night_of_the_living_dead','his_girl_friday','Charade_201601','CC_1916_07_10_TheVagabond','PioneerOne-PilotEpisode','star_wreck_in_the_pirkinning','sita_sings_the_blues','SitaSingsTheBlues','Valkaama','NastyOldPeople']:
    try:
        m=json.load(urllib.request.urlopen('https://archive.org/metadata/'+i,timeout=40)); f=m.get('files',[])
        print('IA ',i,m.get('metadata',{}).get('licenseurl'),[(x['name'],int(float(x.get('size',0))/1e6)) for x in f if x['name'].lower().endswith(('.srt','.vtt','.mp4','.mkv','.ogv','.avi'))][:14])
    except Exception as e: print('NO ',i,e)

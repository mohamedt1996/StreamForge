import json,urllib.request,urllib.parse
def get(u):
    r=urllib.request.Request(u,headers={"User-Agent":"filmbench"});return urllib.request.urlopen(r,timeout=40).read()
Q=["title:(\"tears of steel\")","title:(sintel) AND mediatype:movies","title:(\"cosmos laundromat\")","title:(\"agent 327\")","title:(\"star wreck\")","title:(\"memphis belle\")","title:(\"night of the living dead\") AND year:1968",
"title:(\"battle of midway\") AND mediatype:movies","title:(\"san pietro\") AND mediatype:movies","title:(\"royal wedding\")","title:(\"his girl friday\")","title:(\"charade\") AND year:1963","title:(\"valkaama\")","title:(\"pioneer one\")","title:(\"elephants dream\")","title:(\"sita sings the blues\")","title:(\"to the shores of iwo jima\")","title:(\"gung ho\") AND mediatype:movies","title:(\"big buck bunny\")","title:(\"charge\") AND creator:(blender)","title:(\"caminandes\")","title:(\"spring\") AND creator:(blender)","title:(\"sprite fright\")", "title:(\"apollo\") AND title:(launch) AND collection:nasa"]
for q in Q:
    try:
        u="https://archive.org/advancedsearch.php?"+urllib.parse.urlencode({"q":q,"rows":6,"output":"json","sort[]":"downloads desc"})+"&fl[]=identifier&fl[]=title&fl[]=licenseurl&fl[]=downloads"
        print("##",q)
        for d in json.loads(get(u))["response"]["docs"]: print("  ",d.get("identifier"),"|",str(d.get("title"))[:70],"|",d.get("licenseurl"),"|",d.get("downloads"))
    except Exception as e: print("  !",e)
for u in ["https://media.xiph.org/","https://media.xiph.org/tearsofsteel/","https://media.xiph.org/sintel/","https://media.xiph.org/BBB/","https://media.xiph.org/ED/","https://download.blender.org/demo/movies/","https://download.blender.org/demo/movies/ToS/","https://download.blender.org/durian/movies/"]:
    try:
        import re
        print("##",u,re.findall(r'href="([^"?]+)"',get(u).decode("utf8","replace"))[:80])
    except Exception as e: print("##",u,e)

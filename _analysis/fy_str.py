import re
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()

def clean(t):
    return ''.join(c for c in t if c >= ' ' and c != chr(127))

# UTF-8 strings containing CJK
cjk=[]
seen=set()
for m in re.finditer(rb'[\x20-\x7e\xc2-\xf4][\x20-\x7e\x80-\xbf\xc2-\xf4]{2,}', data):
    b=m.group()
    try: st=b.decode('utf-8')
    except: continue
    if not re.search(r'[\u4e00-\u9fff]', st): continue
    st=clean(st)
    if st in seen: continue
    seen.add(st)
    cjk.append((m.start(), st))
print("CJK distinct strings:", len(cjk))
w=open(r"D:\LX\Ms\Workspace\LoveOFSzh\_analysis\fy_cjk.txt",'w',encoding='utf-8')
for a,st in cjk:
    w.write("%08x\t%s\n" % (a,st))
w.close()

# interesting ascii
keys=['libUE4','com.tencent','com.pubg','libil2cpp','il2cpp','Il2Cpp','GWorld','GNames','GUObjectArray',
      'Actor','Bone','Skeleton','offset','Offset','config','Config','json','Json','hook','Hook','dobby','Dobby',
      'pthread','/proc/','/data/','.so','Android','ANativeWindow','ImGui','imgui','Vertex','Shader','GLSL',
      'Esp','ESP','Aim','aim','Speed','speed','Recoil','recoil','Damage','damage','Magic','magic','Trace','trace']
hits={}
for m in re.finditer(rb'[\x20-\x7e]{5,}', data):
    st=clean(m.group().decode('latin1'))
    for k in keys:
        if k in st:
            hits.setdefault(k,set()).add(st)
            break
print()
for k in keys:
    v=hits.get(k)
    if v and len(v)<=40:
        print("== %s (%d) ==" % (k,len(v)))
        for x in sorted(v)[:25]: print("   ", x)

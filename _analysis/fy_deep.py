import re, collections
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()
RO_LO, RO_HI = 0x7407e0, 0x7407e0+0x38f26c
blob=data[RO_LO:RO_HI]
parts=[p for p in blob.split(b'\x00') if 2<=len(p)<=400]
strs=[]
for p in parts:
    try:
        st=p.decode('utf-8')
    except: continue
    if any(ord(c)<0x20 for c in st): continue
    strs.append(st)
print("strings in .rodata:", len(strs))
kind=collections.Counter()
for st in strs:
    pre = st.split(' ',1)[0]
    kind[pre]+=1
print("== top leading tokens ==")
for k,c in kind.most_common(20): print("  %-20s %d" % (k,c))
funcs=[s for s in strs if s.startswith('Function ')]
print()
print("Function-entries:", len(funcs))
print("sample:")
for f in funcs[:5]: print("   ",f)
print("   ...")
for f in funcs[-5:]: print("   ",f)

print()
print("== anti-cheat / shell / config related ==")
keys=['anogs','ANOGS','gcloud','tp_','TP_','ACE','tencent','Tencent','chmod','system(','/data/','sh -c','su ','config','Configuration','.h','.ini','.json','.txt','maps','/proc','libFY','inject','zygote','magisk','frida','xposed','LSP','riru','ptrace']
hit=collections.defaultdict(set)
for st in strs:
    for k in keys:
        if k in st:
            hit[k].add(st)
for k in keys:
    v=hit.get(k)
    if v:
        print("-- %s (%d) --" % (k,len(v)))
        for x in sorted(v)[:14]: print("     ", x[:150])

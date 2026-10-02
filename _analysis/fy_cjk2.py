import re
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()
RO_LO, RO_HI = 0x7407e0, 0x7407e0+0x38f26c
blob = data[RO_LO:RO_HI]
parts = blob.split(b'\x00')
print("NUL-separated segments in .rodata:", len(parts))
cjk=[]; allstr=[]
for p in parts:
    if len(p) < 2 or len(p) > 300: continue
    try:
        st = p.decode('utf-8')
    except:
        continue
    if any(ord(c) < 0x20 for c in st): continue
    allstr.append(st)
    if re.search(r'[\u4e00-\u9fff]', st):
        cjk.append(st)
print("valid printable strings:", len(allstr))
print("distinct CJK strings:", len(set(cjk)))
seen=[]
s=set()
for x in cjk:
    if x in s: continue
    s.add(x); seen.append(x)
w=open(r"D:\LX\Ms\Workspace\LoveOFSzh\_analysis\fy_cjk2.txt",'w',encoding='utf-8')
for x in seen: w.write(x+"\n")
w.close()
print()
for x in seen[:80]: print("  ", x)

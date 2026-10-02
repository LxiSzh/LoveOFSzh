import numpy as np, struct, json, bisect, collections
path = r"D:/QQDownload/风云国体追踪[V1.0] (1)/风云国体追踪[V1.0]/libs/arm64-v8a/libFY.so"
data = open(path,'rb').read()
TEXT_OFF=0x3be70; TEXT_VA=0x3be70; TEXT_SIZE=0x70496c
words=np.frombuffer(data[TEXT_OFF:TEXT_OFF+TEXT_SIZE], dtype='<u4')
is_adrp=(words & 0x9F000000)==0x90000000
idxs=np.nonzero(is_adrp)[0]
LO,HI=0xcb8148,0xcb8178
refs=collections.defaultdict(list)
for i in idxs:
    i=int(i); ins=int(words[i]); rd=ins&0x1F
    immlo=(ins>>29)&3; immhi=(ins>>5)&0x7FFFF
    imm=(immhi<<2)|immlo
    if imm&(1<<20): imm-=1<<21
    page=( (TEXT_VA+i*4) & ~0xFFF)+(imm<<12)
    for j in (1,2,3,4):
        if i+j>=len(words): break
        w2=int(words[i+j])
        if (w2 & 0xFF800000)==0x91000000 and ((w2>>5)&0x1F)==rd:
            sh=(w2>>22)&1
            t=page+(((w2>>10)&0xFFF)<<(12 if sh else 0))
            if LO<=t<HI: refs[t].append(TEXT_VA+i*4)
            break
        if (w2 & 0xFFC00000)==0xF9400000 and ((w2>>5)&0x1F)==rd:
            t=page+((w2>>10)&0xFFF)*8
            if LO<=t<HI: refs[t].append(TEXT_VA+i*4)
            break
funcs=sorted(json.load(open("D:/LX/Ms/Workspace/LoveOFSzh/_analysis/fy_funcs.json")))
def fof(a):
    j=bisect.bisect_right(funcs,a)-1
    return funcs[j] if j>=0 else 0
print("toggle bytes referenced:", len(refs))
groups=collections.defaultdict(list)
for t,sites in refs.items():
    for s in sites: groups[fof(s)].append((t,s))
print("implementing functions:", len(groups))
print()
print("func        | toggles(idx)                          | n")
for fn,items in sorted(groups.items(), key=lambda kv:-len(kv[1])):
    toggles=sorted(set(t-LO for t,_ in items))
    print("0x%06x   | %-36s | %d" % (fn, ",".join(str(x) for x in toggles), len(items)))

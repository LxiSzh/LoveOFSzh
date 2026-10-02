import numpy as np, json, bisect, collections
path = r"D:/QQDownload/风云国体追踪[V1.0] (1)/风云国体追踪[V1.0]/libs/arm64-v8a/libFY.so"
data = open(path,'rb').read()
TEXT_OFF=0x3be70; TEXT_VA=0x3be70; TEXT_SIZE=0x70496c
words=np.frombuffer(data[TEXT_OFF:TEXT_OFF+TEXT_SIZE], dtype='<u4')
idxs=np.nonzero((words & 0x9F000000)==0x90000000)[0]
watch={0xcb8128:'目标列表/玩家数组?',0xcb8138:'瞄准目标对象',0xcb8008:'?G_0xCB8008',0xcb8118:'自身位置缓存'}
found=collections.defaultdict(list)
for i in idxs:
    i=int(i); ins=int(words[i]); rd=ins&0x1F
    imm=(((ins>>5)&0x7FFFF)<<2)|((ins>>29)&3)
    if imm&(1<<20): imm-=1<<21
    page=((TEXT_VA+i*4)&~0xFFF)+(imm<<12)
    for j in (1,2,3):
        if i+j>=len(words): break
        w2=int(words[i+j])
        if (w2 & 0xFF800000)==0x91000000 and ((w2>>5)&0x1F)==rd:
            t=page+(((w2>>10)&0xFFF)<<(12 if (w2>>22)&1 else 0))
            if t in watch: found[t].append(TEXT_VA+i*4)
            break
        if (w2 & 0xFFC00000)==0xF9400000 and ((w2>>5)&0x1F)==rd:
            t=page+((w2>>10)&0xFFF)*8
            if t in watch: found[t].append(TEXT_VA+i*4)
            break
funcs=sorted(json.load(open("D:/LX/Ms/Workspace/LoveOFSzh/_analysis/fy_funcs.json")))
def fof(a):
    j=bisect.bisect_right(funcs,a)-1
    return funcs[j] if j>=0 else 0
for a,n in watch.items():
    sites=found.get(a,[])
    fns=collections.Counter(fof(s) for s in sites)
    print("%-22s 0x%x  refs=%d" % (n,a,len(sites)))
    for fn,c in fns.most_common(10):
        print("      func 0x%06x  x%d" % (fn,c))

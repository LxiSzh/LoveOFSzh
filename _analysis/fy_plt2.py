import numpy as np, struct, collections
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()
TEXT_OFF=0x3be70; TEXT_VA=0x3be70; TEXT_SIZE=0x70496c
words=np.frombuffer(data[TEXT_OFF:TEXT_OFF+TEXT_SIZE], dtype='<u4')
is_bl=(words & 0xFC000000)==0x94000000
idxs=np.nonzero(is_bl)[0]
want={'DobbyHook':0x3b1a0,'DobbySymbolResolver':0x3bb50,'DobbyCodePatch':0x3bb80}
sites=collections.defaultdict(list)
cnt=collections.Counter()
for i in idxs:
    i=int(i); w=int(words[i])
    imm=w & 0x03FFFFFF
    if imm & (1<<25): imm-= 1<<26
    pc=TEXT_VA+i*4; t=pc+(imm<<2)
    for k,v in want.items():
        if t==v: sites[k].append(pc); cnt[k]+=1
print("== BL to Dobby PLT ==")
for k in want: print("  %-22s %d" % (k, cnt[k]))
for k in ('DobbyHook','DobbySymbolResolver','DobbyCodePatch'):
    if sites[k]:
        print()
        print("  %s sites:" % k)
        for pc in sorted(sites[k]): print("     0x%06x" % pc)

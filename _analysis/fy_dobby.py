import numpy as np, struct, collections
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()
TEXT_OFF=0x3be70; TEXT_VA=0x3be70; TEXT_SIZE=0x70496c
words=np.frombuffer(data[TEXT_OFF:TEXT_OFF+TEXT_SIZE], dtype='<u4')
n=len(words)
# BL: 100101 imm26
is_bl=(words & 0xFC000000)==0x94000000
idxs=np.nonzero(is_bl)[0]
targets={'DobbyHook':0x73a1cc,'DobbySymbolResolver':0x73b40c,'DobbyCodePatch':0x73d9b0}
cnt=collections.Counter()
sites=collections.defaultdict(list)
for i in idxs:
    i=int(i)
    w=int(words[i])
    imm=w & 0x03FFFFFF
    if imm & (1<<25): imm-= 1<<26
    pc=TEXT_VA+i*4
    t=pc+(imm<<2)
    for k,v in targets.items():
        if t==v:
            cnt[k]+=1; sites[k].append(pc)
print("== BL counts to Dobby API ==")
for k in targets: print("  %-22s %d" % (k,cnt[k]))
print()
for k,v in sites.items():
    print("== %s sites ==" % k)
    for pc in sorted(v): print("   0x%06x" % pc)
    print()
# also find the PLT index for key libc funcs
dynstr=data[0x11178:0x11178+0x18c28]
def ds(o):
    e=dynstr.find(b'\0',o); return dynstr[o:e].decode('latin1','replace')
plt={}
for i in range(0x2c70//24):
    r_info=struct.unpack_from('<QQq',data,0x37440+i*24)[1]
    plt[0x3a0b0+32+16*i]=ds(struct.unpack_from('<I',data,0x4470+(r_info>>32)*24)[0])
print("== PLT stubs of interest ==")
for a,name in sorted(plt.items()):
    if name in ('system','open','read','write','mmap','mprotect','dl_iterate_phdr','dlsym','syscall','pthread_create','fopen','fread'):
        print("  0x%06x  %s" % (a,name))

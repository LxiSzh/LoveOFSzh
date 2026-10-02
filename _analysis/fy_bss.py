import numpy as np, struct, collections
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()
TEXT_OFF=0x3be70; TEXT_VA=0x3be70; TEXT_SIZE=0x70496c
words=np.frombuffer(data[TEXT_OFF:TEXT_OFF+TEXT_SIZE], dtype='<u4')
is_adrp=(words & 0x9F000000)==0x90000000
idxs=np.nonzero(is_adrp)[0]
watch={
 0xcb8110:'bss.libUE4_handle',
 0xcb81b0:'bss.ue4_0F5C9628_ptr',
 0xcb81c0:'bss.libanogs_handle',
 0xcb81c8:'bss.libgcloud_handle',
 0xcb83d0:'bss.orig_eglSwapBuffers',
 0xcb83a0:'bss.orig_hook2',
 0xcb83a8:'bss.orig_hook3',
 0xcb83b0:'bss.orig_hook4',
 0xcb83b8:'bss.orig_hook5',
 0xcb83c8:'bss.orig_hook6',
}
res=collections.defaultdict(list)
for i in idxs:
    i=int(i); ins=int(words[i]); rd=ins & 0x1F
    immlo=(ins>>29)&3; immhi=(ins>>5)&0x7FFFF
    imm=(immhi<<2)|immlo
    if imm & (1<<20): imm-= 1<<21
    pc=TEXT_VA+i*4
    page=(pc & ~0xFFF)+(imm<<12)
    for j in (1,2,3,4):
        if i+j>=len(words): break
        w2=int(words[i+j])
        if (w2 & 0xFF800000)==0x91000000 and ((w2>>5)&0x1F)==rd:
            t=page+((w2>>10)&0xFFF << (12 if (w2>>22)&1 else 0))
            if t in watch: res[t].append(pc)
            break
        if (w2 & 0xFFC00000)==0xF9400000 and ((w2>>5)&0x1F)==rd:
            t=page+((w2>>10)&0xFFF)*8
            if t in watch: res[t].append(pc)
            break
print("== references to watch slots ==")
for a,name in watch.items():
    v=res.get(a,[])
    print("  %-26s 0x%x : %d refs %s" % (name,a,len(v),[hex(x) for x in v[:12]]))

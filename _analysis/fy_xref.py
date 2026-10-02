import numpy as np, struct
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()

def find_str(st):
    b = st.encode()
    i = data.find(b + b'\x00')
    return i

targets = {
 'libanogs.so':'libanogs.so',
 'libgcloud.so':'libgcloud.so',
 'libUE4.so':'libUE4.so',
 'chmod_cmd':'chmod 777 /data/data/com.tencent.igce/configurations.h',
 'imgui.ini':'imgui.ini',
 'imgui_log.txt':'imgui_log.txt',
 'libFY.so':'libFY.so',
 'libEGL.so':'libEGL.so',
 'libGLESv2.so':'libGLESv2.so',
 'Dobby':'Dobby',
}
tv={}
for k,st in targets.items():
    a=find_str(st); tv[k]=a
    print("%-14s 0x%x  %s" % (k,a,st[:60]))
print()
tgt = {a:k for k,a in tv.items() if a>0}

TEXT_OFF=0x3be70; TEXT_VA=0x3be70; TEXT_SIZE=0x70496c
words=np.frombuffer(data[TEXT_OFF:TEXT_OFF+TEXT_SIZE], dtype='<u4')
is_adrp=(words & 0x9F000000)==0x90000000
idxs=np.nonzero(is_adrp)[0]
print("ADRP count:", len(idxs))
hits=[]
for i in idxs:
    i=int(i)
    ins=int(words[i])
    rd=ins & 0x1F
    immlo=(ins>>29)&3; immhi=(ins>>5)&0x7FFFF
    imm=(immhi<<2)|immlo
    if imm & (1<<20): imm-= 1<<21
    pc=TEXT_VA+i*4
    page=(pc & ~0xFFF)+(imm<<12)
    for j in (1,2,3,4):
        if i+j>=len(words): break
        ins2=int(words[i+j])
        if (ins2 & 0xFF800000)==0x91000000:
            rn=(ins2>>5)&0x1F
            if rn==rd:
                imm12=(ins2>>10)&0xFFF; sh=(ins2>>22)&3
                t=page+(imm12<<(12 if sh==1 else 0))
                if t in tgt:
                    hits.append((pc,tgt[t],t))
                break
        elif (ins2 & 0xFFC00000)==0xF9400000:
            rn=(ins2>>5)&0x1F
            if rn==rd:
                imm12=(ins2>>10)&0xFFF
                t=page+imm12*8
                if t in tgt:
                    hits.append((pc,tgt[t],t))
                break
        else:
            # other instruction touching rd -> stop
            if (ins2 & 0x1F)==rd and (ins2>>24) & 0x1F in (0b01010000,): pass
print()
print("== xrefs to targets ==")
for pc,k,t in sorted(hits):
    print("  0x%06x -> %-14s (0x%x)" % (pc,k,t))

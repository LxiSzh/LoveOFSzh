import struct, io
from capstone import *
from capstone.arm64 import *
path = r"D:/QQDownload/风云国体追踪[V1.0] (1)/风云国体追踪[V1.0]/libs/arm64-v8a/libFY.so"
data = open(path,'rb').read()
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
insns=list(md.disasm(data[0x3be70:0x3be70+0x70496c],0x3be70))
res=[]
for n,insn in enumerate(insns):
    if not (insn.mnemonic=='strh' and insn.op_str.endswith('x1, #0xc]')): continue
    win=insns[max(0,n-18):n+1]
    page={}; mov_lo=None; mov_hi=None; w9=None; src=None; dest=None
    for p in win:
        o=p.op_str
        if p.mnemonic=='adrp':
            page[p.reg_name(p.operands[0].reg)]=p.operands[1].imm
        elif p.mnemonic=='add' and o.startswith('x1, x1, #') and 'x1' in page:
            dest=page['x1']+int(o.split('#')[1],16)
        elif p.mnemonic=='mov' and o.startswith('w8, #') and mov_lo is None:
            mov_lo=int(o.split('#')[1],16)
        elif p.mnemonic=='movk' and o.startswith('w8,'):
            mov_hi=int(o.split('#')[1].split(',')[0],16)
        elif p.mnemonic=='mov' and o.startswith('w9, #') and w9 is None:
            w9=int(o.split('#')[1],16)
        elif p.mnemonic=='ldr' and o.startswith('d0, ['):
            b=o.split('[')[1].split(',')[0].strip()
            if b in page: src=page[b]+p.operands[1].mem.disp
    if src is None: continue
    w8=((mov_hi or 0)<<16)|(mov_lo or 0)
    s8=data[src:src+8]; k8=data[src+8:src+16]
    if len(s8)<8 or len(k8)<8: continue
    b=bytearray(13)
    for i in range(8): b[i]=s8[i]^k8[i]
    w8b=struct.pack('<I',w8); w9b=struct.pack('<H',w9 or 0)
    for i in range(4): b[8+i]=w8b[i]^k8[i]
    b[12]=w9b[0]^k8[4]
    res.append((insn.address,dest,src,bytes(b)))
res.sort(key=lambda r:r[1] or 0)
lines=["decoded hidden labels: %d" % len(res)]
for a,dest,src,b in res:
    try: t=b.decode('utf-8')
    except Exception: t='<invalid> '+b.hex(' ')
    lines.append("  init@0x%06x  buf=0x%x  src=0x%x  ->  %s" % (a,dest or 0,src,ascii(t)))
open("D:/LX/Ms/Workspace/LoveOFSzh/_analysis/fy_hidden3.txt","w",encoding="ascii").write(chr(10).join(lines))
print("ok", len(res))
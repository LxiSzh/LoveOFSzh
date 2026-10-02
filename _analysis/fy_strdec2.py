import struct
from capstone import *
from capstone.arm64 import *
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
insns=list(md.disasm(data[0x3be70:0x3be70+0x70496c],0x3be70))

blocks=[]
for n,insn in enumerate(insns):
    if not (insn.mnemonic=='strh' and insn.op_str.endswith('x1, #0xc]')): continue
    dest=None; mov_lo=None; mov_hi=None; w9=None; src=None
    x1page=None; xRpages={}
    for j in range(n-1, max(0,n-18), -1):
        p=insns[j]; o=p.op_str
        if p.mnemonic=='adrp':
            rn=p.reg_name(p.operands[0].reg)
            xRpages[rn]=p.operands[1].imm
        elif p.mnemonic=='add' and o.startswith('x1, x1, #') and 'x1' in xRpages:
            dest=xRpages['x1']+int(o.split('#')[1],16)
        elif p.mnemonic=='mov' and o.startswith('w8, #') and mov_lo is None:
            mov_lo=int(o.split('#')[1],16)
        elif p.mnemonic=='movk' and o.startswith('w8,'):
            mov_hi=int(o.split('#')[1].split(',')[0],16)
        elif p.mnemonic=='mov' and o.startswith('w9, #') and w9 is None:
            w9=int(o.split('#')[1],16)
        elif p.mnemonic=='ldr' and o.startswith('d0, ['):
            b=o.split('[')[1].split(',')[0].strip()
            if b in xRpages:
                src=xRpages[b]+p.operands[1].mem.disp
    w8=((mov_hi or 0)<<16)|(mov_lo or 0)
    raw = (data[src:src+8] if src else b'') + struct.pack('<I', w8) + struct.pack('<H', w9 or 0)
    blocks.append((insn.address, dest, src, raw))
print("blocks:", len(blocks))
for a,dest,src,raw in blocks:
    print()
    print("init@0x%06x  buf=0x%x  src=0x%x" % (a, dest or 0, src or 0))
    print("   raw : %s" % raw.hex(' '))
    try:
        print("   ascii: %r" % raw[:13].decode('utf-8'))
    except Exception as e:
        print("   ascii: <invalid utf8>")

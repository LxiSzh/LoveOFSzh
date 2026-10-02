import struct
from capstone import *
from capstone.arm64 import *
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
insns=list(md.disasm(data[0x3be70:0x3be70+0x70496c],0x3be70))
idx={i.address:n for n,i in enumerate(insns)}

# ---- A. find 14-byte static-string inits: strh wN, [x1, #0xc]
stored={}
for n,insn in enumerate(insns):
    if insn.mnemonic=='strh' and insn.op_str.endswith('[x1, #0xc]'):
        w8=None; w9=None; dsrc=None; dst=None
        for j in range(n-1, max(0,n-14), -1):
            p=insns[j]
            if p.mnemonic=='mov' and w8 is None and p.op_str.startswith('w8, #'): w8=int(p.op_str.split('#')[1],16)
            elif p.mnemonic=='movk' and p.op_str.startswith('w8,'):
                w8 = (w8 or 0) | (int(p.op_str.split('#')[1].split(',')[0],16)<<16)
            elif p.mnemonic=='mov' and w9 is None and p.op_str.startswith('w9, #'): w9=int(p.op_str.split('#')[1],16)
            elif p.mnemonic=='ldr' and p.op_str.startswith('d0, ['):
                m=p.operands[1].mem
                # base reg from adrp #0x740000
                b=p.op_str.split('[')[1].split(',')[0]
                dsrc=p.operands[1].mem.disp
            elif p.mnemonic=='add' and p.op_str.startswith('x1, x1, #'):
                dst=int(p.op_str.split('#')[1],16)  # page unknown here
        stored[n]=(w8,w9,dsrc)

# ---- B. find decode blocks in menu: ldr d0,[x9,#K]; eor v0.8b,v1.8b,v0.8b
cur={}
dec={}
cur_dst=None; cur_key=None; b=[None]*6
for n,insn in enumerate(insns):
    a=insn.address
    if not (0x41c78<=a<=0x43970): 
        pass
    m=insn.mnemonic; ops=insn.operands
    if m=='adrp' and len(ops)>=2: cur[insn.reg_name(ops[0].reg)]=ops[1].imm
    elif m in ('add','sub') and len(ops)>=3 and ops[1].type==ARM64_OP_REG and ops[2].type==ARM64_OP_IMM:
        rd=insn.reg_name(ops[0].reg); rn=insn.reg_name(ops[1].reg)
        if rn in cur:
            v=cur[rn]+ops[2].imm if m=='add' else cur[rn]-ops[2].imm
            cur[rd]=v
        else: cur.pop(rd,None)
    elif m=='mov' and len(ops)>=2 and ops[1].type==ARM64_OP_REG:
        rd=insn.reg_name(ops[0].reg); rn=insn.reg_name(ops[1].reg)
        if rn in cur: cur[rd]=cur[rn]
        else: cur.pop(rd,None)
    else:
        if ops and ops[0].type==ARM64_OP_REG and m not in ('cmp','tst','cmn','b','bl','cbz','cbnz','tbz','tbnz','ret','str','stp','stur','strb','strh'):
            cur.pop(insn.reg_name(ops[0].reg),None)
    # record raw bytes for later manual join
print("strh-init blocks found:", len(stored))
# dump the raw init constants
out=[]
for n,(w8,w9,dsrc) in sorted(stored.items()):
    out.append((insns[n].address, w8, w9, dsrc))
for a,w8,w9,dsrc in out[:40]:
    print("  0x%06x  w8=0x%08x w9=0x%04x  rodata_disp=%s" % (a, w8 or 0, w9 or 0, hex(dsrc) if dsrc is not None else None))

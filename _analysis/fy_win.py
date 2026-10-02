import struct
from capstone import *
from capstone.arm64 import *
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
text=data[0x3be70:0x3be70+0x70496c]
insns=list(md.disasm(text,0x3be70))
byaddr={i.address:i for i in insns}
def cstr(a):
    if a<0 or a>=len(data): return None
    e=data.find(b'\x00',a)
    if e<0 or e-a>200: return None
    try: return data[a:e].decode('utf-8','replace')
    except: return None
dynstr=data[0x11178:0x11178+0x18c28]
def ds(o):
    e=dynstr.find(b'\0',o); return dynstr[o:e].decode('latin1','replace')
# PLT map
plt={}
for i in range(0x2c70//24):
    r_info=struct.unpack_from('<QQq',data,0x37440+i*24)[1]
    plt[0x3a0b0+32+16*i]=ds(struct.unpack_from('<I',data,0x4470+(r_info>>32)*24)[0])
regs={}
def dump(lo,hi,title):
    print("===== %s [0x%x-0x%x] =====" % (title,lo,hi))
    local={}
    # seed: recompute regs from function-ish start; just start fresh at lo
    for insn in insns:
        if insn.address<lo-0x200 or insn.address>hi: continue
        if insn.address>=lo:
            pass
    cur={}
    start=lo-0x100
    for insn in insns:
        if insn.address<start or insn.address>hi: continue
        m=insn.mnemonic; ops=insn.operands; note=''
        if m=='adrp' and len(ops)>=2: cur[insn.reg_name(ops[0].reg)]=ops[1].imm
        elif m in ('add','sub') and len(ops)>=3 and ops[1].type==ARM64_OP_REG and ops[2].type==ARM64_OP_IMM:
            rd=insn.reg_name(ops[0].reg); rn=insn.reg_name(ops[1].reg)
            if rn in cur:
                v=cur[rn]+ops[2].imm if m=='add' else cur[rn]-ops[2].imm
                cur[rd]=v
                if 0x7407e0<=v<0xacfa4c:
                    t=cstr(v); note=' ; %r' % t if t else ''
            else: cur.pop(rd,None)
        elif m=='mov' and len(ops)>=2 and ops[1].type==ARM64_OP_REG:
            rd=insn.reg_name(ops[0].reg); rn=insn.reg_name(ops[1].reg)
            if rn in cur: cur[rd]=cur[rn]
            else: cur.pop(rd,None)
        elif m=='bl' and ops and ops[0].type==ARM64_OP_IMM and ops[0].imm in plt:
            note=' ; %s' % plt[ops[0].imm]
        else:
            if ops and ops[0].type==ARM64_OP_REG and m not in ('cmp','tst','cmn','b','bl','cbz','cbnz','tbz','tbnz','ret','str','stp','stur','strb','strh'):
                cur.pop(insn.reg_name(ops[0].reg),None)
        if insn.address>=lo:
            print("0x%06x  %-8s %-46s%s" % (insn.address,m,insn.op_str,note))
    print()
dump(0x3cb60,0x3cbb0,'system(chmod) A')
dump(0x43a00,0x43a40,'chmod ref C / module load')
dump(0x44440,0x444f0,'libUE4 / libanogs / libgcloud')

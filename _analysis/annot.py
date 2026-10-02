import struct, bisect
from capstone import *
from capstone.arm64 import *
path = r"D:\QQDownload\馒头呀.sh"
data = open(path,'rb').read()
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
insns=list(md.disasm(data[0xfdf0:0xfdf0+0x1bda8],0xfdf0))
starts=[i.address for i in insns if i.mnemonic=='bti' and i.op_str=='c']
def func_of(a):
    i=bisect.bisect_right(starts,a)-1
    return starts[i] if i>=0 else None
# main end
i=starts.index(0xfe5c)
print("main 0xfe5c -> next func 0x%x" % starts[i+1])

dynstr=data[0xd3c:0xd3c+0x2fd]
def s(o):
    e=dynstr.find(b'\0',o); return dynstr[o:e].decode('latin1')
plt={}
for i2 in range(0x678//24):
    r_offset,r_info,r_addend=struct.unpack_from('<QQq',data,0x7430+i2*24)
    st_name=struct.unpack_from('<I',data,0x348+(r_info>>32)*24)[0]
    plt[0x2bba0+32+16*i2]=s(st_name)

def cstr(addr):
    if addr<0 or addr>=len(data): return None
    e=data.find(b'\0',addr)
    if e<0 or e-addr>220: return None
    try: return data[addr:e].decode('utf-8')
    except: return None

def annotate(lo,hi):
    lines=[]; regs={}
    for insn in insns:
        if insn.address<lo or insn.address>hi: continue
        m=insn.mnemonic; ops=insn.operands; note=''
        if m=='adrp' and len(ops)>=2: regs[insn.reg_name(ops[0].reg)]=ops[1].imm
        elif m in ('add','sub') and len(ops)>=3 and ops[1].type==ARM64_OP_REG and ops[2].type==ARM64_OP_IMM:
            rd=insn.reg_name(ops[0].reg); rn=insn.reg_name(ops[1].reg)
            if rn in regs:
                v=regs[rn]+ops[2].imm if m=='add' else regs[rn]-ops[2].imm
                regs[rd]=v
                if 0x7aa8<=v<0xb3b0 or 0x2d050<=v<0x2f340:
                    t=cstr(v); note=' ; "%s"' % t if t else ' ; ->0x%x'%v
            else: regs.pop(rd,None)
        elif m=='mov' and len(ops)>=2 and ops[1].type==ARM64_OP_REG:
            rd=insn.reg_name(ops[0].reg); rn=insn.reg_name(ops[1].reg)
            if rn in regs: regs[rd]=regs[rn]
            else: regs.pop(rd,None)
        elif m in ('ldr','ldrb','ldrh','ldrsw') and len(ops)>=2 and ops[1].type==ARM64_OP_MEM:
            rd=insn.reg_name(ops[0].reg); rn=insn.reg_name(ops[1].mem.base)
            if rn in regs:
                v=regs[rn]+ops[1].mem.disp; regs[rd]=v
                if 0x2d050<=v<0x2f340:
                    q=struct.unpack_from('<Q',data,v)[0]
                    t=cstr(q); note=' ; [0x%x]=0x%x%s'%(v,q,' "%s"'%t if t else '')
            else: regs.pop(rd,None)
        elif m=='bl' and ops and ops[0].type==ARM64_OP_IMM and ops[0].imm in plt:
            note=' ; %s' % plt[ops[0].imm]
        elif m in ('b','bl','cbz','cbnz') and ops and ops[0].type==ARM64_OP_IMM:
            note=' ; -> sub_%x' % ops[0].imm
        else:
            if ops and ops[0].type==ARM64_OP_REG and m not in ('cmp','tst','cmn','cbz','cbnz','tbz','tbnz','ret','str','stp','stur','strb','strh'):
                regs.pop(insn.reg_name(ops[0].reg),None)
        lines.append("0x%06x  %-8s %-42s%s" % (insn.address,m,insn.op_str,note))
    return lines

open(r"D:\LX\Ms\Workspace\LoveOFSzh\_analysis\main.asm","w",encoding="utf-8").write("\n".join(annotate(0xfe5c, starts[starts.index(0xfe5c)+1]-4)))
print("written main.asm")

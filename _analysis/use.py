import struct, json, re
from capstone import *
from capstone.arm64 import *
path = r"D:\QQDownload\馒头呀.sh"
data = open(path,'rb').read()
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
TEXT_OFF,TEXT_ADDR,TEXT_SIZE = 0xfdf0,0xfdf0,0x1bda8
text = data[TEXT_OFF:TEXT_OFF+TEXT_SIZE]

insns = list(md.disasm(text, TEXT_ADDR))
byaddr = {i.address: i for i in insns}
print("insns:", len(insns))

# function starts = 'bti c'
starts = [i.address for i in insns if i.mnemonic=='bti' and i.op_str=='c']
print("bti-c count:", len(starts))
import bisect
def func_of(a):
    i = bisect.bisect_right(starts, a)-1
    return starts[i] if i>=0 else None

# resolve string refs
def cstr(addr):
    if addr<0 or addr>=len(data): return None
    e=data.find(b'\0',addr)
    if e<0 or e-addr>200: return None
    try: return data[addr:e].decode('utf-8')
    except: return None

regs={}
found={}
for insn in insns:
    m=insn.mnemonic; ops=insn.operands
    if m=='adrp' and len(ops)>=2:
        regs[insn.reg_name(ops[0].reg)]=ops[1].imm
    elif m in ('add','sub') and len(ops)>=3 and ops[1].type==ARM64_OP_REG and ops[2].type==ARM64_OP_IMM:
        rd=insn.reg_name(ops[0].reg); rn=insn.reg_name(ops[1].reg)
        if rn in regs:
            v=regs[rn]+ops[2].imm if m=='add' else regs[rn]-ops[2].imm
            regs[rd]=v
            st=cstr(v)
            if st and (0x7aa8<=v<0xb3b0):
                for key in ('pubgm','tencent','UE4','/proc','CheckMe','gpiochip','/dev','ro.arch','exynos','lanran','wanbai','video188','Ckanri','yptn','[+]','==========','%s/%s','pixel vector','krmobile','78+','stdin','stdout','stderr'):
                    if key in st:
                        found.setdefault(key,[]).append((insn.address,v,st,func_of(insn.address)))
        else: regs.pop(rd,None)
    elif m=='mov' and len(ops)>=2 and ops[1].type==ARM64_OP_REG:
        rd=insn.reg_name(ops[0].reg); rn=insn.reg_name(ops[1].reg)
        if rn in regs: regs[rd]=regs[rn]
        else: regs.pop(rd,None)
    elif m in ('ldr','ldrb','ldrh','ldrsw') and len(ops)>=2 and ops[1].type==ARM64_OP_MEM:
        rd=insn.reg_name(ops[0].reg); rn=insn.reg_name(ops[1].mem.base)
        if rn in regs: regs[rd]=regs[rn]+ops[1].mem.disp
        else: regs.pop(rd,None)
    else:
        if ops and ops[0].type==ARM64_OP_REG and m not in ('cmp','tst','cmn','b','bl','cbz','cbnz','tbz','tbnz','ret','str','stp','stur','strb','strh'):
            regs.pop(insn.reg_name(ops[0].reg),None)

for k,v in found.items():
    print()
    print("### %s" % k)
    for a,va,st,fn in v:
        print("   use@0x%06x va=0x%06x func=0x%06x  %r" % (a,va,fn if fn else 0,st))

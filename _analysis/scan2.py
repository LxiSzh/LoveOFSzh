import struct, re
from capstone import *
from capstone.arm64 import *

path = r"D:\QQDownload\馒头呀.sh"
data = open(path,'rb').read()
TEXT_OFF, TEXT_ADDR, TEXT_SIZE = 0xfdf0, 0xfdf0, 0x1bda8
RODATA_LO, RODATA_HI = 0x7aa8, 0x7aa8+0x3908

# ---- 1. 4-byte pointer/offset scan ----
targets = {0x7cc3:'com.rekoo.pubgm',0x7d64:'com.tencent.ig',0x8a8f:'com.vng.pubgmobile',
 0x7d2c:'libUE4.so',0x84e4:'/proc/%d/maps',0x8503:'CheckMe',0x952a:'/proc/%d',
 0x85d7:'gpiochip',0x8845:'/dev',0x92df:'ro.arch',0x8f2e:'com.pubg.krmobile',
 0x7f01:'[+] ',0x87b5:'==========',0x8160:'exynos9810'}
print("== 4-byte LE scan ==")
for t,nm in targets.items():
    hits=[hex(o) for o in range(len(data)-4) if struct.unpack_from('<I',data,o)[0]==t]
    if hits: print("  %-22s 0x%x -> %s" % (nm,t,hits))
print("  (done)")

# ---- 2. all adrp+add resolved into rodata ----
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
text = data[TEXT_OFF:TEXT_OFF+TEXT_SIZE]
regs={}
hits=[]
for insn in md.disasm(text, TEXT_ADDR):
    m=insn.mnemonic; ops=insn.operands
    if m=='adrp' and len(ops)>=2:
        regs[insn.reg_name(ops[0].reg)]=ops[1].imm
    elif m in ('add','sub') and len(ops)>=3 and ops[1].type==ARM64_OP_REG and ops[2].type==ARM64_OP_IMM:
        rd=insn.reg_name(ops[0].reg); rn=insn.reg_name(ops[1].reg)
        if rn in regs:
            v=regs[rn]+ops[2].imm if m=='add' else regs[rn]-ops[2].imm
            regs[rd]=v
            if RODATA_LO<=v<RODATA_HI: hits.append((insn.address,v))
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

print()
print("== adrp+add targets inside .rodata: %d ==" % len(hits))
vas=sorted(set(v for _,v in hits))
print("distinct VAs:", " ".join(hex(v) for v in vas))

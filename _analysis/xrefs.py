import struct, re
from capstone import *
from capstone.arm64 import *

path = r"D:\QQDownload\馒头呀.sh"
data = open(path,'rb').read()

TEXT_OFF, TEXT_ADDR, TEXT_SIZE = 0xfdf0, 0xfdf0, 0x1bda8
RODATA = (0x7aa8, 0x7aa8+0x3908)
DATARELRO = (0x2d050, 0x2d050+0x22f0)
GOT_PLT = (0x2f5d0, 0x2f5d0+0x240)
DATA = (0x30810, 0x30810+0x68)

md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN)
md.detail = True

def cstr(addr):
    # translate vaddr->file offset (single LOAD segment mapping: off == vaddr for first LOAD area)
    off = addr
    if off < 0 or off >= len(data): return None
    e = data.find(b'\0', off)
    if e < 0 or e-off > 200: return None
    s = data[off:e]
    try:
        t = s.decode('utf-8')
    except: return None
    return t

text = data[TEXT_OFF:TEXT_OFF+TEXT_SIZE]
regs = {}
xrefs = []
prev = []
for insn in md.disasm(text, TEXT_ADDR):
    m = insn.mnemonic
    ops = insn.operands
    if m == 'adrp' and len(ops) >= 2:
        rd = insn.reg_name(ops[0].reg)
        imm = ops[1].imm
        regs[rd] = imm
    elif m in ('add','sub') and len(ops) >= 3 and ops[1].type == ARM64_OP_REG and ops[2].type == ARM64_OP_IMM:
        rd = insn.reg_name(ops[0].reg)
        rn = insn.reg_name(ops[1].reg)
        if rn in regs:
            base = regs[rn]
            v = base + ops[2].imm if m=='add' else base - ops[2].imm
            regs[rd] = v
        elif rd != rn:
            regs.pop(rd, None)
    elif m in ('ldr','ldrb','ldrh','ldrsw') and len(ops) >= 2:
        rd = insn.reg_name(ops[0].reg)
        # adrp+ldr (literal / offset)
        if ops[1].type == ARM64_OP_MEM:
            rn = insn.reg_name(ops[1].mem.base)
            disp = ops[1].mem.disp
            if rn in regs:
                v = regs[rn] + disp
                regs[rd] = v
                for lo,hi,nm in ((RODATA[0],RODATA[1],'rodata'),(DATARELRO[0],DATARELRO[1],'data.rel.ro'),(GOT_PLT[0],GOT_PLT[1],'got.plt'),(DATA[0],DATA[1],'.data')):
                    if lo <= v < hi:
                        xrefs.append((insn.address, nm, v, cstr(v)))
                        break
            else:
                regs.pop(rd, None)
        else:
            regs.pop(rd, None)
    elif m == 'mov' and len(ops)>=2 and ops[1].type==ARM64_OP_REG:
        rd=insn.reg_name(ops[0].reg); rn=insn.reg_name(ops[1].reg)
        if rn in regs: regs[rd]=regs[rn]
        else: regs.pop(rd,None)
    else:
        # invalidate written reg
        if ops and ops[0].type == ARM64_OP_REG and m not in ('cmp','tst','cmn','b','bl','cbz','cbnz','tbz','tbnz','ret','str','stp','stur','strb','strh'):
            regs.pop(insn.reg_name(ops[0].reg), None)

with open(r"D:\LX\Ms\Workspace\LoveOFSzh\_analysis\xrefs.txt","w",encoding="utf-8") as f:
    for a,nm,v,s in xrefs:
        f.write("%06x  %-12s %06x  %s\n" % (a,nm,v,repr(s)))
print("xrefs:", len(xrefs))

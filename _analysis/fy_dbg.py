from capstone import *
from capstone.arm64 import *
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
lo=0x44458; hi=0x44680
for insn in md.disasm(data[lo:hi], lo):
    ops=insn.operands
    d=[]
    for o in ops:
        t={1:'REG',2:'IMM',3:'MEM',4:'FP',5:'CIMM'}.get(o.type,str(o.type))
        extra=''
        if o.type==ARM64_OP_MEM: extra=' base=%s disp=0x%x' % (insn.reg_name(o.mem.base), o.mem.disp)
        if o.type==ARM64_OP_IMM: extra=' imm=0x%x' % o.imm
        if o.type==ARM64_OP_REG: extra=' reg=%s' % insn.reg_name(o.reg)
        d.append(t+extra)
    print("0x%06x %-8s %-40s | %s" % (insn.address, insn.mnemonic, insn.op_str, " || ".join(d)))

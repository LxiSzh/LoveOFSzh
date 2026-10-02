import struct
from capstone import *
from capstone.arm64 import *
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
dynstr=data[0x11178:0x11178+0x18c28]
def ds(o):
    e=dynstr.find(b'\0',o); return dynstr[o:e].decode('latin1','replace')
plt={}
for i in range(0x2c70//24):
    r_info=struct.unpack_from('<QQq',data,0x37440+i*24)[1]
    plt[0x3a0b0+32+16*i]=ds(struct.unpack_from('<I',data,0x4470+(r_info>>32)*24)[0])
def cstr(a):
    e=data.find(b'\x00',a)
    return data[a:e].decode('utf-8','replace') if 0<=a<len(data) and e>0 and e-a<200 else None
for lo,hi,name in ((0x8f4f8,0x8f5c0,'sub_8f4f8'),(0xa3938,0xa39c0,'sub_a3938'),(0x8fe7c,0x8ff00,'sub_8fe7c')):
    print("===== %s =====" % name)
    n=0
    for insn in md.disasm(data[lo:hi], lo):
        note=''
        ops=insn.operands
        if insn.mnemonic=='bl' and ops and ops[0].type==ARM64_OP_IMM and ops[0].imm in plt:
            note=' ; %s'%plt[ops[0].imm]
        print("  0x%06x  %-8s %-40s%s" % (insn.address,insn.mnemonic,insn.op_str,note))
        n+=1
        if n>26: break
    print()

import struct, re
from capstone import *
from capstone.arm64 import *
path = r"D:\QQDownload\馒头呀.sh"
data = open(path,'rb').read()
print("UPX marker:", data.find(b'UPX!'))
print("gzip/xz/zlib markers:", [hex(m) for m in re.finditer(b'\x1f\x8b', data)][:5])
print("PK zip:", data.find(b'PK\x03\x04'))
print("tail 32 bytes:", data[-32:].hex())
print("last section ends at 0x%x, shoff=0x%x, shnum*64=0x%x" % (0x2e9ac+0x11b, 0x2eac8, 29*64))
print()
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
insns=list(md.disasm(data[0xfdf0:0xfdf0+0x1bda8],0xfdf0))
byaddr={i.address:i for i in insns}
# print annotated 0x2b798 function
dynstr=data[0xd3c:0xd3c+0x2fd]
def s(o):
    e=dynstr.find(b'\0',o); return dynstr[o:e].decode('latin1')
plt={}
for i in range(0x678//24):
    r_info=struct.unpack_from('<QQq',data,0x7430+i*24)[1]
    plt[0x2bba0+32+16*i]=s(struct.unpack_from('<I',data,0x348+(r_info>>32)*24)[0])
def cstr(a):
    if a<0 or a>=len(data): return None
    e=data.find(b'\0',a)
    if e<0 or e-a>200: return None
    try: return data[a:e].decode('utf-8')
    except: return None
regs={}
print("== sub_2b798 (ro.arch / exynos9810) ==")
for insn in insns:
    if insn.address < 0x2b798 or insn.address > 0x2bb60: 
        continue
    m=insn.mnemonic; ops=insn.operands; note=''
    if m=='adrp' and len(ops)>=2: regs[insn.reg_name(ops[0].reg)]=ops[1].imm
    elif m in ('add','sub') and len(ops)>=3 and ops[1].type==ARM64_OP_REG and ops[2].type==ARM64_OP_IMM:
        rd=insn.reg_name(ops[0].reg); rn=insn.reg_name(ops[1].reg)
        if rn in regs:
            v=regs[rn]+ops[2].imm if m=='add' else regs[rn]-ops[2].imm
            regs[rd]=v
            if 0x7aa8<=v<0xb3b0:
                t=cstr(v); note=' ; %r' % t if t else ''
        else: regs.pop(rd,None)
    elif m=='mov' and len(ops)>=2 and ops[1].type==ARM64_OP_REG:
        rd=insn.reg_name(ops[0].reg); rn=insn.reg_name(ops[1].reg)
        if rn in regs: regs[rd]=regs[rn]
        else: regs.pop(rd,None)
    elif m=='bl' and ops and ops[0].type==ARM64_OP_IMM and ops[0].imm in plt:
        note=' ; %s'%plt[ops[0].imm]
    else:
        if ops and ops[0].type==ARM64_OP_REG and m not in ('cmp','tst','cmn','b','bl','cbz','cbnz','tbz','tbnz','ret','str','stp','stur','strb','strh'):
            regs.pop(insn.reg_name(ops[0].reg),None)
    print("0x%06x  %-8s %-40s%s" % (insn.address,m,insn.op_str,note))

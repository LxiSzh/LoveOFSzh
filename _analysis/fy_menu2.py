import struct
from capstone import *
from capstone.arm64 import *
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
insns=list(md.disasm(data[0x3be70:0x3be70+0x70496c],0x3be70))
dynstr=data[0x11178:0x11178+0x18c28]
def ds(o):
    e=dynstr.find(b'\0',o); return dynstr[o:e].decode('latin1','replace')
plt={}
for i in range(0x2c70//24):
    r_info=struct.unpack_from('<QQq',data,0x37440+i*24)[1]
    plt[0x3a0b0+32+16*i]=ds(struct.unpack_from('<I',data,0x4470+(r_info>>32)*24)[0])
def cstr(a):
    if a<0 or a>=len(data): return None
    e=data.find(b'\x00',a)
    if e<0 or e-a>250: return None
    try: return data[a:e].decode('utf-8','replace')
    except: return None
cur={}
lo,hi=0x41c78,0x43970
results=[]
for insn in insns:
    if insn.address<lo or insn.address>hi: continue
    m=insn.mnemonic; ops=insn.operands
    if m=='adrp' and len(ops)>=2:
        cur[insn.reg_name(ops[0].reg)]=ops[1].imm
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
    elif m=='bl' and ops and ops[0].type==ARM64_OP_IMM:
        t=ops[0].imm
        if t in (0x8f4f8,0x8fe7c,0xa3938,0x98a7c,0x8dd20,0x5d29c):
            x0=cur.get('x0'); x1=cur.get('x1')
            lbl=cstr(x0) if x0 else None
            kind=plt.get(t,'sub_%x'%t)
            results.append((insn.address,kind,lbl,x1))
    else:
        if ops and ops[0].type==ARM64_OP_REG and m not in ('cmp','tst','cmn','b','bl','cbz','cbnz','tbz','tbnz','ret','str','stp','stur','strb','strh'):
            cur.pop(insn.reg_name(ops[0].reg),None)
print("ImGui controls found:", len(results))
GB=0xcb8148
for a,kind,lbl,ptr in results:
    ns = ""
    if ptr is not None and GB<=ptr<GB+0x100:
        ns = "G_0xCB8148+0x%02x (%s[%d])" % (ptr-GB, 'ESP', ptr-GB)
    elif ptr is not None:
        ns = "0x%x" % ptr
    print("  0x%06x  %-18s  %-22s  %s" % (a,kind,(lbl or '?')[:22],ns))

import struct
from capstone import *
from capstone.arm64 import *
path = r"D:/QQDownload/风云国体追踪[V1.0] (1)/风云国体追踪[V1.0]/libs/arm64-v8a/libFY.so"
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
    if not (0<=a<len(data)): return None
    e=data.find(b'\x00',a)
    return data[a:e].decode('utf-8','replace') if e>0 and e-a<200 else None
BUF={0xcb8408:'全屏窗口',0xcb8448:'弹道追踪',0xcb8460:'相机追踪',0xcb8478:'函数自瞄',
     0xcb8490:'忽略掩体',0xcb84a8:'忽略倒地',0xcb84c0:'忽略人机',0xcb84d8:'自动开火',
     0xcb84f0:'自动闪镜',0xcb8508:'快捷忽略',0xcb8520:'三称广角',0xcb8538:'大厅一套',
     0xcb8550:'参数配置',0xcb8568:'视角调节',0xcb8580:'路飞调节',0xcb8598:'保存配置',
     0xcb85b0:'加载配置',0xcb85c8:'删除配置'}
GB=0xcb8148
cur={}; out=[]
lines=[]
for insn in insns:
    a=insn.address
    if a<0x41c78 or a>0x43970: continue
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
        if t in (0x8f4f8,0x8fe7c,0xa3938,0x98a7c):
            x0=cur.get('x0'); x1=cur.get('x1'); x2=cur.get('x2')
            lbl=cstr(x0) if (x0 and 0x7407e0<=x0<0xad0000) else None
            if lbl is None and x0 in BUF: lbl='[dec]'+BUF[x0]
            if lbl is None and x2 and 0x7407e0<=x2<0x980000: lbl='fmt:'+(cstr(x2) or '')
            ns=''
            if x1 is not None and GB<=x1<GB+0x80: ns='G_0x%X (idx %d)'%(x1,x1-GB)
            elif x1 is not None: ns='0x%X'%x1
            kind={0x8f4f8:'Checkbox',0x8fe7c:'RadioButton',0xa3938:'CollapsingHeader',0x98a7c:'SliderFloat'}.get(t,'?')
            lines.append("%-15s %-34s %s" % (kind, (lbl or '?'), ns))
    else:
        if ops and ops[0].type==ARM64_OP_REG and m not in ('cmp','tst','cmn','b','bl','cbz','cbnz','tbz','tbnz','ret','str','stp','stur','strb','strh'):
            cur.pop(insn.reg_name(ops[0].reg),None)
open("D:/LX/Ms/Workspace/LoveOFSzh/_analysis/fy_features.txt","w",encoding="ascii").write(chr(10).join(ascii(l) for l in lines))
print("controls:", len(lines))
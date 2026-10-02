import json, bisect, collections
from capstone import *
from capstone.arm64 import *
path = r"D:/QQDownload/风云国体追踪[V1.0] (1)/风云国体追踪[V1.0]/libs/arm64-v8a/libFY.so"
data = open(path,'rb').read()
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
md.skipdata=True
funcs=sorted(json.load(open("D:/LX/Ms/Workspace/LoveOFSzh/_analysis/fy_funcs.json")))
FS=set(funcs)
def fof(a):
    j=bisect.bisect_right(funcs,a)-1
    return funcs[j] if j>=0 else 0
def N(n):
    if n.startswith('w') and n[1:].isdigit(): return 'x'+n[1:]
    if n=='wzr': return 'xzr'
    return n
TOG=0xCB8148
regs={}
res=collections.defaultdict(set)
curfn=None
for insn in md.disasm(data[0x3be70:0x3be70+0x70496c], 0x3be70):
    a=insn.address
    if a in FS: regs={}
    m=insn.mnemonic; ops=insn.operands
    rd=N(insn.reg_name(ops[0].reg)) if (ops and ops[0].type==ARM64_OP_REG) else None
    if m=='adrp' and len(ops)>=2:
        regs[rd]=('abs',ops[1].imm)
    elif m in ('add','sub') and len(ops)>=3 and ops[1].type==ARM64_OP_REG and ops[2].type==ARM64_OP_IMM:
        rn=N(insn.reg_name(ops[1].reg)); v=regs.get(rn)
        if v and v[0]=='abs':
            nv=v[1]+ops[2].imm if m=='add' else v[1]-ops[2].imm
            regs[rd]=('tog',0) if nv==TOG else ('abs',nv)
        elif v and v[0]=='tog':
            regs[rd]=('tog', v[1]+ops[2].imm if m=='add' else v[1]-ops[2].imm)
        else: regs.pop(rd,None)
    elif m=='mov' and len(ops)>=2 and ops[1].type==ARM64_OP_REG:
        v=regs.get(N(insn.reg_name(ops[1].reg)))
        if v: regs[rd]=v
        else: regs.pop(rd,None)
    elif m in ('ldr','ldrb','ldrh','ldrsb','ldrsh','ldur','ldurb','ldurh','str','strb','strh','stur','sturb','sturh') and len(ops)>=2 and ops[1].type==ARM64_OP_MEM:
        mem=ops[1].mem; rn=N(insn.reg_name(mem.base))
        v=regs.get(rn)
        isld=m.startswith('ld')
        idx=None
        if v and v[0]=='tog':
            if not mem.index and mem.disp>=0: idx=v[1]+mem.disp
        if idx is not None:
            res[fof(a)].add(idx)
        if isld:
            regs.pop(rd,None)
    else:
        if rd and m not in ('cmp','tst','cmn','b','bl','cbz','cbnz','tbz','tbnz','ret','br','blr'):
            regs.pop(rd,None)
print("functions touching toggle array:", len(res))
NAMES={0:'绘制人数',1:'绘制射线',2:'绘制骨骼',3:'绘制血量',4:'绘制信息',5:'绘制距离',6:'路飞提醒',7:'绘制盒子',8:'隐藏人机',
 9:'弹道追踪',10:'相机追踪',11:'函数自瞄',12:'函数设置',16:'忽略掩体',17:'忽略倒地',18:'忽略人机',19:'自动开火',20:'自动闪镜',21:'快捷忽略',22:'三称广角',44:'大厅一套',
 24:'视角调节',32:'路飞调节',36:'枪械射速',40:'射速调节'}
for fn,idxs in sorted(res.items(), key=lambda kv:-len(kv[1])):
    lbl=", ".join("%d(%s)"%(i,NAMES.get(i,'?')) for i in sorted(idxs))
    print("  0x%06x  ->  %s" % (fn, lbl))

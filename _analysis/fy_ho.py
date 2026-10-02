import json, bisect, collections
from capstone import *
from capstone.arm64 import *
path = r"D:/QQDownload/风云国体追踪[V1.0] (1)/风云国体追踪[V1.0]/libs/arm64-v8a/libFY.so"
data = open(path,'rb').read()
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
md.skipdata=True
funcs=sorted(json.load(open("D:/LX/Ms/Workspace/LoveOFSzh/_analysis/fy_funcs.json")))
def extent(start):
    i=bisect.bisect_right(funcs,start)      # first FDE strictly after start
    return funcs[i+1] if i+1<len(funcs) else start+0x4000
def N(n):
    if n.startswith('w') and n[1:].isdigit(): return 'x'+n[1:]
    if n=='wzr': return 'xzr'
    if n=='wsp': return 'sp'
    return n
def analyze(start, end, label):
    print("===== %s   [0x%x - 0x%x, %d bytes] =====" % (label,start,end,end-start))
    regs={}
    for i in range(8): regs['x%d'%i]=('arg',i)
    regs['sp']=('sp',0)
    acc=collections.defaultdict(list)
    for insn in md.disasm(data[start:end], start):
        m=insn.mnemonic; ops=insn.operands
        rd=N(insn.reg_name(ops[0].reg)) if (ops and ops[0].type==ARM64_OP_REG) else None
        if m=='adrp' and len(ops)>=2:
            regs[rd]=('abs',ops[1].imm)
        elif m in ('add','sub') and len(ops)>=3 and ops[1].type==ARM64_OP_REG and ops[2].type==ARM64_OP_IMM:
            rn=N(insn.reg_name(ops[1].reg)); v=regs.get(rn)
            if v and v[0] in ('arg','abs','argd','gd','sp'):
                regs[rd]=(v[0], v[1]+ops[2].imm if m=='add' else v[1]-ops[2].imm)
            else: regs.pop(rd,None)
        elif m=='mov' and len(ops)>=2 and ops[1].type==ARM64_OP_REG:
            v=regs.get(N(insn.reg_name(ops[1].reg)))
            if v: regs[rd]=v
            else: regs.pop(rd,None)
        elif m.startswith(('ldr','ldur','str','stur')) and len(ops)>=2 and ops[1].type==ARM64_OP_MEM:
            mem=ops[1].mem; rn=N(insn.reg_name(mem.base)); v=regs.get(rn)
            isld=m.startswith('ld')
            if v and not mem.index:
                if v[0]=='arg': acc['arg%d + 0x%x'%(v[1],mem.disp)].append((insn.address,'ld' if isld else 'st'))
                elif v[0]=='argd': acc['*(arg%d+0x%x) + 0x%x'%(v[1],v[2],mem.disp)].append((insn.address,'ld' if isld else 'st'))
                elif v[0]=='abs': acc['G_0x%x'%(v[1]+mem.disp)].append((insn.address,'ld' if isld else 'st'))
                elif v[0]=='gd': acc['*(G_0x%x) + 0x%x'%(v[1],mem.disp)].append((insn.address,'ld' if isld else 'st'))
            if isld:
                if v and v[0]=='arg': regs[rd]=('argd',v[1],mem.disp)
                elif v and v[0]=='argd': regs[rd]=('argd',v[1],v[2]+mem.disp)
                elif v and v[0]=='abs': regs[rd]=('gd',v[1]+mem.disp)
                elif v and v[0]=='gd': regs[rd]=('gd',v[1]+mem.disp)
                else: regs.pop(rd,None)
        else:
            if rd and m not in ('cmp','tst','cmn','b','bl','cbz','cbnz','tbz','tbnz','ret','br','blr'):
                regs.pop(rd,None)
    if not acc: print("   (none)")
    for k in sorted(acc):
        st=acc[k]
        kind = "ld" if all(x[1]=='ld' for x in st) else ("st" if all(x[1]=='st' for x in st) else "ld+st")
        print("   %-30s %-5s n=%d  @%s" % (k, kind, len(st), ",".join("0x%x"%x[0] for x in st[:3])))
    print()
HOOKS=[(0x3EC34,'sub_3EC34 <- libUE4+0x07258EA4  弹道追踪/函数自瞄'),
       (0x3F0E0,'sub_3F0E0 <- libUE4+0x072B12E0  弹道追踪/函数自瞄'),
       (0x3F21C,'sub_3F21C <- libUE4+0x07961494  弹道追踪/函数自瞄'),
       (0x3F424,'sub_3F424 <- libUE4+0x0AF1AFC8  弹道追踪'),
       (0x401B0,'sub_401B0 <- libUE4+0x09193C6C')]
for s,l in HOOKS:
    analyze(s, extent(s), l)

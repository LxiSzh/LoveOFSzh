import json, bisect, collections, struct
from capstone import *
from capstone.arm64 import *
path = r"D:/QQDownload/风云国体追踪[V1.0] (1)/风云国体追踪[V1.0]/libs/arm64-v8a/libFY.so"
data = open(path,'rb').read()
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
md.skipdata=True
funcs=sorted(json.load(open("D:/LX/Ms/Workspace/LoveOFSzh/_analysis/fy_funcs.json")))
def extent(s):
    i=bisect.bisect_right(funcs,s)
    return funcs[i+1] if i+1<len(funcs) else s+0x4000
dynstr=data[0x11178:0x11178+0x18c28]
def ds(o):
    e=dynstr.find(b'\0',o); return dynstr[o:e].decode('latin1','replace')
plt={}
for i in range(0x2c70//24):
    r_info=struct.unpack_from('<QQq',data,0x37440+i*24)[1]
    plt[0x3a0b0+32+16*i]=ds(struct.unpack_from('<I',data,0x4470+(r_info>>32)*24)[0])
def N(n):
    if n.startswith('w') and n[1:].isdigit(): return 'x'+n[1:]
    if n=='wzr': return 'xzr'
    if n=='wsp': return 'sp'
    return n
def analyze(start,label):
    end=extent(start)
    print("##### %s  [0x%x-0x%x, %d B] #####" % (label,start,end,end-start))
    regs={}
    for i in range(8): regs['x%d'%i]=['arg%d'%i,0]
    regs['sp']=['sp',0]
    acc=collections.defaultdict(list); calls=collections.Counter()
    for insn in md.disasm(data[start:end], start):
        m=insn.mnemonic; ops=insn.operands
        rd=N(insn.reg_name(ops[0].reg)) if (ops and ops[0].type==ARM64_OP_REG) else None
        if m=='adrp' and len(ops)>=2:
            regs[rd]=['0x%x'%ops[1].imm,0]
        elif m in ('add','sub') and len(ops)>=3 and ops[1].type==ARM64_OP_REG and ops[2].type==ARM64_OP_IMM:
            rn=N(insn.reg_name(ops[1].reg)); v=regs.get(rn)
            if v:
                regs[rd]=[v[0], v[1]+(ops[2].imm if m=='add' else -ops[2].imm)]
            else: regs.pop(rd,None)
        elif m=='mov' and len(ops)>=2 and ops[1].type==ARM64_OP_REG:
            v=regs.get(N(insn.reg_name(ops[1].reg)))
            if v: regs[rd]=[v[0],v[1]]
            else: regs.pop(rd,None)
        elif m.startswith(('ldr','ldur','str','stur')) and len(ops)>=2 and ops[1].type==ARM64_OP_MEM:
            mem=ops[1].mem; rn=N(insn.reg_name(mem.base)); v=regs.get(rn)
            isld=m.startswith('ld')
            if v and not mem.index:
                key="(%s + 0x%x)"%(v[0], v[1]+mem.disp)
                acc[key].append((insn.address,'ld' if isld else 'st'))
                if isld:
                    regs[rd]=['*(%s + 0x%x)'%(v[0], v[1]+mem.disp), 0]
                else:
                    pass
            elif isld: regs.pop(rd,None)
        elif m=='bl' and ops and ops[0].type==ARM64_OP_IMM:
            t=ops[0].imm
            calls[plt.get(t,'sub_%x'%t)]+=1
            for r in list(regs):
                if r.startswith('x') and r not in ('x29','x30'): regs.pop(r,None)
        else:
            if rd and m not in ('cmp','tst','cmn','b','bl','cbz','cbnz','tbz','tbnz','ret','br','blr'):
                regs.pop(rd,None)
    print("  -- memory accesses --")
    for k in sorted(acc):
        st=acc[k]; kind="ld" if all(x[1]=='ld' for x in st) else ("st" if all(x[1]=='st' for x in st) else "ld+st")
        print("    %-52s %-5s n=%d" % (k,kind,len(st)))
    print("  -- calls --")
    print("    "+", ".join("%s x%d"%(k,v) for k,v in calls.most_common(18)))
    print()
for s,l in [(0x3F560,'过滤族 忽略掩体/倒地/人机'),(0x3FAD4,'自动开火/自动闪镜'),(0x3D998,'idx28/路飞调节'),(0x401B0,'Hook5')]:
    analyze(s,l)

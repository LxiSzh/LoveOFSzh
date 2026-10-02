import collections, struct
from capstone import *
from capstone.arm64 import *
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()
TEXT_OFF=0x3be70; TEXT_VA=0x3be70; TEXT_SIZE=0x70496c
blob = data[TEXT_OFF:TEXT_OFF+TEXT_SIZE]
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
md.skipdata = True
LIBUE4_SLOT = 0xcb8110
base_offs = collections.defaultdict(set)
deref_offs = collections.defaultdict(set)
regs = {}
count=0
def bits(insn):
    return int.from_bytes(insn.bytes, 'little')
def clr(rd): regs.pop(rd, None)
for insn in md.disasm(blob, TEXT_VA):
    count += 1
    m = insn.mnemonic; ops = insn.operands
    rd = None
    if ops and ops[0].type == ARM64_OP_REG:
        rd = insn.reg_name(ops[0].reg)
    if m == 'adrp' and len(ops)>=2:
        regs[rd] = ('abs', ops[1].imm)
    elif m in ('add','sub') and len(ops)>=3:
        rn = insn.reg_name(ops[1].reg); o2 = ops[2]
        if o2.type == ARM64_OP_IMM:
            v = regs.get(rn)
            if v and v[0]=='abs':
                regs[rd] = ('abs', v[1]+o2.imm if m=='add' else v[1]-o2.imm)
            elif v and v[0] in ('base','deref'):
                nv = v[1]+o2.imm if m=='add' else v[1]-o2.imm
                regs[rd] = (v[0], nv)
                (base_offs if v[0]=='base' else deref_offs)[nv].add(insn.address)
            else: clr(rd)
        elif o2.type == ARM64_OP_REG:
            v1 = regs.get(rn); v2 = regs.get(insn.reg_name(o2.reg))
            w = bits(insn); sh = ((w>>22)&3)*0  # placeholder
            # ADD (shifted register): bits[23:22]=shift, [15:10]=imm6
            ss = (w>>22)&3; imm6 = (w>>10)&0x3f
            if ss==0 and imm6==0: shamt=0
            elif ss==0: shamt=imm6
            else: shamt=None
            if m=='add' and shamt is not None and v1 and v2:
                if v1[0] in ('base','deref') and v2[0]=='const':
                    nv=v1[1]+(v2[1]<<shamt); regs[rd]=(v1[0],nv)
                    (base_offs if v1[0]=='base' else deref_offs)[nv].add(insn.address)
                elif v2[0] in ('base','deref') and v1[0]=='const':
                    nv=v2[1]+(v1[1]<<shamt); regs[rd]=(v2[0],nv)
                    (base_offs if v2[0]=='base' else deref_offs)[nv].add(insn.address)
                else: clr(rd)
            else: clr(rd)
        else: clr(rd)
    elif m in ('ldr','ldrb','ldrh','ldrsw','ldur','ldurb','ldurh','ldursw','str','strb','strh','stur','sturb','sturh') and len(ops)>=2 and ops[1].type==ARM64_OP_MEM:
        mem = ops[1].mem
        rn = insn.reg_name(mem.base); disp = mem.disp
        idx = insn.reg_name(mem.index) if mem.index else None
        v = regs.get(rn); vi = regs.get(idx) if idx else None
        addr = None
        if v and v[0]=='abs': addr = v[1]+disp
        if idx:
            if v and v[0]=='base' and vi and vi[0]=='const':
                off = v[1]+disp+vi[1]
                if m.startswith('ld'):
                    regs[rd] = ('deref', off); deref_offs[off].add(insn.address)
                continue
            if v and v[0]=='deref' and vi and vi[0]=='const':
                off = v[1]+disp+vi[1]
                if m.startswith('ld'):
                    regs[rd] = ('deref2', off); deref_offs[off].add(insn.address)
                continue
            if m.startswith('ld'): clr(rd)
            continue
        if addr is not None:
            if addr == LIBUE4_SLOT and m.startswith('ld'):
                regs[rd] = ('base', 0)
            elif m.startswith('ld'):
                regs[rd] = ('mem', addr)
            continue
        if v and v[0] in ('base','deref','deref2'):
            off = v[1]+disp
            if m.startswith('ld'):
                nk = {'base':'deref','deref':'deref2','deref2':'deref3'}[v[0]]
                regs[rd] = (nk, off); deref_offs[off].add(insn.address)
            else:
                (base_offs if v[0]=='base' else deref_offs)[off].add(insn.address)
        else:
            if m.startswith('ld'): clr(rd)
    elif m in ('mov','movz') and len(ops)>=2 and ops[1].type==ARM64_OP_IMM:
        w = bits(insn); hw=(w>>21)&3
        regs[rd] = ('const', (ops[1].imm & 0xffff) << (hw*16))
    elif m == 'movk' and len(ops)>=2 and ops[1].type==ARM64_OP_IMM:
        w = bits(insn); hw=(w>>21)&3; sh=hw*16
        prev = regs.get(rd); base = prev[1] if (prev and prev[0]=='const') else 0
        regs[rd] = ('const', (base & ~(0xffff<<sh)) | ((ops[1].imm & 0xffff)<<sh))
    elif m == 'mov' and len(ops)>=2 and ops[1].type==ARM64_OP_REG:
        v = regs.get(insn.reg_name(ops[1].reg))
        regs[rd] = v if v else None
        if not v: clr(rd)
    else:
        if rd and m not in ('cmp','tst','cmn','b','bl','cbz','cbnz','tbz','tbnz','ret','br','blr'):
            clr(rd)
print("analyzed:", count)
print("base-relative offsets:", len(base_offs))
print("deref-relative offsets:", len(deref_offs))
import json
json.dump({'base':{hex(k):sorted(v) for k,v in base_offs.items()},
           'deref':{hex(k):sorted(v) for k,v in deref_offs.items()}},
          open(r"D:\LX\Ms\Workspace\LoveOFSzh\_analysis\fy_offsets.json",'w'))
print()
print("== libUE4 base-relative offsets (top 60 by refcount) ==")
for off,sites in sorted(base_offs.items(), key=lambda kv:-len(kv[1]))[:60]:
    print("  0x%08X  x%-3d  %s" % (off, len(sites), ",".join("0x%x"%s for s in sorted(sites)[:4])))

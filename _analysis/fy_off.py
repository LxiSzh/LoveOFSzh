import collections
from capstone import *
from capstone.arm64 import *
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()
TEXT_OFF=0x3be70; TEXT_VA=0x3be70; TEXT_SIZE=0x70496c
blob = data[TEXT_OFF:TEXT_OFF+TEXT_SIZE]
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
md.skipdata = True
LIBUE4_SLOT = 0xcb8110
offsets = collections.defaultdict(set)
coverage = 0
regs = {}
MASK64 = (1<<64)-1
def clr(rd): regs.pop(rd, None)
for insn in md.disasm(blob, TEXT_VA):
    m = insn.mnemonic; ops = insn.operands
    coverage += 1
    try:
        if m == 'adrp' and len(ops)>=2:
            regs[insn.reg_name(ops[0].reg)] = ('abs', ops[1].imm)
        elif m in ('add','sub') and len(ops)>=3:
            rd = insn.reg_name(ops[0].reg); rn = insn.reg_name(ops[1].reg)
            o2 = ops[2]
            if o2.type == ARM64_OP_IMM:
                v = regs.get(rn)
                if v and v[0]=='abs':
                    regs[rd] = ('abs', v[1]+o2.imm if m=='add' else v[1]-o2.imm)
                elif v and v[0]=='base':
                    nv = v[1]+o2.imm if m=='add' else v[1]-o2.imm
                    regs[rd] = ('base', nv)
                    offsets[nv].add(insn.address)
                else: clr(rd)
            elif o2.type == ARM64_OP_REG:
                v1 = regs.get(rn); v2 = regs.get(insn.reg_name(o2.reg))
                if m=='add' and v1 and v2:
                    if v1[0]=='base' and v2[0]=='const':
                        offs = v1[1]+v2[1]; regs[rd]=('base',offs); offsets[offs].add(insn.address)
                    elif v2[0]=='base' and v1[0]=='const':
                        offs = v2[1]+v1[1]; regs[rd]=('base',offs); offsets[offs].add(insn.address)
                    else: clr(rd)
                else: clr(rd)
            else: clr(rd)
        elif m in ('ldr','ldrb','ldrh','ldrsw','ldur','ldurb','ldurh','ldursw') and len(ops)>=2 and ops[1].type==ARM64_OP_MEM:
            rd = insn.reg_name(ops[0].reg)
            rn = insn.reg_name(ops[1].mem.base); disp = ops[1].mem.disp
            v = regs.get(rn)
            if v and v[0]=='abs':
                addr = v[1]+disp
                if addr == LIBUE4_SLOT:
                    regs[rd] = ('base', 0)
                else:
                    regs[rd] = ('mem', addr)
            elif v and v[0]=='base':
                regs[rd] = ('deref', v[1]+disp)
            else: clr(rd)
        elif m in ('mov','movz') and len(ops)>=2 and ops[1].type==ARM64_OP_IMM:
            rd = insn.reg_name(ops[0].reg)
            regs[rd] = ('const', ops[1].imm & MASK64)
        elif m == 'mov' and len(ops)>=2 and ops[1].type==ARM64_OP_REG:
            rn = insn.reg_name(ops[1].reg)
            regs[insn.reg_name(ops[0].reg)] = regs.get(rn) and tuple(regs[rn]) or None
            if regs.get(insn.reg_name(ops[0].reg)) is None: clr(insn.reg_name(ops[0].reg))
        elif m == 'movk' and len(ops)>=3:
            rd = insn.reg_name(ops[0].reg)
            prev = regs.get(rd)
            base = prev[1] if (prev and prev[0]=='const') else 0
            sh = 0
            if ops[2].type == ARM64_OP_IMM: sh = ops[2].imm
            elif len(ops)>=4 and ops[3].type == ARM64_OP_IMM: sh = ops[3].imm
            val = (base & ~(0xffff << sh)) | ((ops[1].imm & 0xffff) << sh)
            regs[rd] = ('const', val & MASK64)
        else:
            if ops and ops[0].type == ARM64_OP_REG:
                nm = insn.reg_name(ops[0].reg)
                if m not in ('cmp','tst','cmn','b','bl','cbz','cbnz','tbz','tbnz','ret','str','stp','stur','strb','strh','br','blr'):
                    clr(nm)
    except Exception:
        if ops and ops[0].type==ARM64_OP_REG: clr(insn.reg_name(ops[0].reg))
print("instructions analyzed:", coverage)
print("distinct base-relative offsets:", len(offsets))
arr = sorted(offsets.items())
w=open(r"D:\LX\Ms\Workspace\LoveOFSzh\_analysis\fy_offsets.txt",'w')
for off, sites in arr:
    w.write("0x%08x  n=%d  sites=%s\n" % (off, len(sites), ",".join("0x%x"%s for s in sorted(sites)[:8])))
w.close()
for off, sites in arr[:70]:
    print("  0x%08x  x%-3d %s" % (off, len(sites), ",".join("0x%x"%s for s in sorted(sites)[:5])))

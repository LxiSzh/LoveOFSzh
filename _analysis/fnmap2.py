import struct, bisect, collections
from capstone import *
from capstone.arm64 import *
path = r'D:\\QQDownload\\馒头呀.sh'
data = open(path,'rb').read()
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
insns = list(md.disasm(data[0xfdf0:0xfdf0+0x1bda8], 0xfdf0))
starts = [i.address for i in insns if i.mnemonic=='bti' and i.op_str=='c']
dynstr=data[0xd3c:0xd3c+0x2fd]
def s(o):
    e=dynstr.find(b'\\0',o); return dynstr[o:e].decode('latin1')
plt={}
for i in range(0x678//24):
    r_info=struct.unpack_from('<QQq',data,0x7430+i*24)[1]
    plt[0x2bba0+32+16*i]=s(struct.unpack_from('<I',data,0x348+(r_info>>32)*24)[0])
def cstr(a):
    if a<0 or a>=len(data): return None
    e=data.find(b'\\0',a)
    if e<0 or e-a>200: return None
    try: return data[a:e].decode('utf-8')
    except: return None
def clean(t):
    return ''.join(c for c in t if c >= ' ' and c != chr(127))
def owner(a):
    i=bisect.bisect_right(starts,a)-1
    return starts[i] if i>=0 else None
fn_calls=collections.defaultdict(set)
fn_strs=collections.defaultdict(set)
fn_internal=collections.defaultdict(set)
regs={}
for insn in insns:
    m=insn.mnemonic; ops=insn.operands
    if insn.address in starts: regs={}
    f=owner(insn.address)
    if m=='adrp' and len(ops)>=2:
        regs[insn.reg_name(ops[0].reg)]=ops[1].imm
    elif m in ('add','sub') and len(ops)>=3 and ops[1].type==ARM64_OP_REG and ops[2].type==ARM64_OP_IMM:
        rd=insn.reg_name(ops[0].reg); rn=insn.reg_name(ops[1].reg)
        if rn in regs:
            v=regs[rn]+ops[2].imm if m=='add' else regs[rn]-ops[2].imm
            regs[rd]=v
            if 0x7aa8<=v<0xb3b0:
                t=cstr(v)
                if t and len(t)>3 and 'itanium_demangle' not in t and 'DWARF' not in t and 'libunwind' not in t:
                    fn_strs[f].add(clean(t))
        else: regs.pop(rd,None)
    elif m=='mov' and len(ops)>=2 and ops[1].type==ARM64_OP_REG:
        rd=insn.reg_name(ops[0].reg); rn=insn.reg_name(ops[1].reg)
        if rn in regs: regs[rd]=regs[rn]
        else: regs.pop(rd,None)
    elif m=='bl' and ops and ops[0].type==ARM64_OP_IMM:
        t=ops[0].imm
        if t in plt: fn_calls[f].add(plt[t])
        elif 0xfdf0<=t<0x2bb98: fn_internal[f].add(t)
    else:
        if ops and ops[0].type==ARM64_OP_REG and m not in ('cmp','tst','cmn','b','bl','cbz','cbnz','tbz','tbnz','ret','str','stp','stur','strb','strh'):
            regs.pop(insn.reg_name(ops[0].reg),None)
lines=['| # | 函数 | 大小(字节) | 内部调用 | 调用的 libc | 引用字符串(节选) |','|---|---|---|---|---|---|']
for i,a in enumerate(starts):
    end = starts[i+1] if i+1<len(starts) else 0x2bb98
    cl = sorted(fn_calls[a]); strs = sorted(fn_strs[a])[:6]
    disp = ' / '.join(x[:26] for x in strs)
    lines.append('| %d | sub_%x | %d | %d | %s | %s |' % (i+1,a,end-a,len(fn_internal[a]),', '.join(cl) if cl else '-', disp if disp else '-'))
open(r'D:\\LX\\Ms\\Workspace\\LoveOFSzh\\_analysis\\functions.md','w',encoding='utf-8').write(chr(10).join(lines))
print('functions:', len(starts), 'lines:', len(lines))
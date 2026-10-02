import struct
from capstone import *
from capstone.arm64 import *
path = r"D:\QQDownload\馒头呀.sh"
data = open(path,'rb').read()
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
insns=list(md.disasm(data[0xfdf0:0xfdf0+0x1bda8],0xfdf0))
dynstr=data[0xd3c:0xd3c+0x2fd]
def s(o):
    e=dynstr.find(b'\0',o); return dynstr[o:e].decode('latin1')
plt={}
for i in range(0x678//24):
    r_info=struct.unpack_from('<QQq',data,0x7430+i*24)[1]
    plt[0x2bba0+32+16*i]=s(struct.unpack_from('<I',data,0x348+(r_info>>32)*24)[0])
idx={i.address:n for n,i in enumerate(insns)}
sites=[i.address for i in insns if i.mnemonic=='bl' and i.operands and i.operands[0].type==ARM64_OP_IMM and plt.get(i.operands[0].imm)=='ioctl']

rows=[]
prev=None
for a in sites:
    n=idx[a]
    lo = idx[prev]+1 if prev else 0
    cmd=None; size=None; base=None; addrreg=None
    for insn in insns[lo:n]:
        t=insn.op_str
        if insn.mnemonic=='mov' and t.startswith('w1, #'): cmd=t.split('#')[1]
        if insn.mnemonic=='add' and t.startswith('x2, sp, #'): base=t.split('#')[1]
        if insn.mnemonic=='mov' and (t.startswith('w10, #') or t.startswith('w11, #') or t.startswith('w12, #')):
            size=t
    # find addr store: str xN, [sp, #base+8]
    addroff=None
    if base:
        b=int(base,16)
        want=b+8
        for insn in insns[max(lo,n-40):n]:
            if insn.mnemonic=='str' and insn.op_str.endswith('[sp, #%s]'%hex(want)):
                addrreg=insn.op_str.split(',')[0].strip()
    rows.append((a,cmd,base,addrreg))
prev=None
for r in rows: pass
# second pass with prev tracking
rows=[]
prev=None
for a in sites:
    n=idx[a]
    lo = idx[prev]+1 if prev else 0
    cmd=None; base=None; addrreg=None
    for insn in insns[lo:n]:
        t=insn.op_str
        if insn.mnemonic=='mov' and t.startswith('w1, #'): cmd=t.split('#')[1]
        if insn.mnemonic=='add' and t.startswith('x2, sp, #'): base=t.split('#')[1]
        if insn.mnemonic=='mov' and t.startswith('w1, #'): pass
    if base:
        want=int(base,16)+8
        for insn in reversed(insns[lo:n]):
            if insn.mnemonic=='str' and insn.op_str.endswith('[sp, #%s]'%hex(want)):
                addrreg=insn.op_str.split(',')[0].strip(); break
    rows.append((a,cmd,base,addrreg))
    prev=a
print("%-10s %-8s %-8s %s" % ("site","cmd","struct","addr_reg"))
for a,cmd,base,addrreg in rows:
    flag='  <== WRITE' if cmd=='0x802' else ('  (get module base)' if cmd=='0x803' else '')
    print("0x%06x  %-6s  %-8s %s%s" % (a,cmd,base,addrreg,flag))

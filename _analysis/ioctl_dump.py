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
ioctl_sites=[i.address for i in insns if i.mnemonic=='bl' and i.operands and i.operands[0].type==ARM64_OP_IMM and plt.get(i.operands[0].imm)=='ioctl']
out=[]
for a in ioctl_sites:
    n=idx[a]
    out.append("### ioctl @ 0x%06x" % a)
    for insn in insns[max(0,n-11):n+2]:
        out.append("    0x%06x  %-8s %s" % (insn.address, insn.mnemonic, insn.op_str))
    out.append("")
open(r"D:\LX\Ms\Workspace\LoveOFSzh\_analysis\ioctl_sites.txt",'w',encoding='utf-8').write(chr(10).join(out))
print("ioctl sites:", len(ioctl_sites))

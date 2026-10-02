import struct
from capstone import *
from capstone.arm64 import *
path = r"D:\QQDownload\馒头呀.sh"
data = open(path,'rb').read()
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
insns=list(md.disasm(data[0xfdf0:0xfdf0+0x1bda8],0xfdf0))
out=[]
for lo,hi,title in ((0x105b0,0x10618,'write#2 @0x10610'),
                    (0x10c38,0x10c88,'write#4 @0x10c80'),
                    (0x10f20,0x10f74,'write#5 @0x10f6c'),
                    (0x10fb0,0x1101c,'write#6 @0x11018')):
    out.append("===== %s =====" % title)
    for insn in insns:
        if lo<=insn.address<=hi:
            out.append("  0x%06x  %-8s %s" % (insn.address,insn.mnemonic,insn.op_str))
    out.append("")
txt=chr(10).join(out)
open(r"D:\LX\Ms\Workspace\LoveOFSzh\_analysis\writes.txt",'w',encoding='utf-8').write(txt)
print(txt)

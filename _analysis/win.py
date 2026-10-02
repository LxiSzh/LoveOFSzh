import struct
from capstone import *
from capstone.arm64 import *
path = r"D:\QQDownload\馒头呀.sh"
data = open(path,'rb').read()
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
insns=list(md.disasm(data[0xfdf0:0xfdf0+0x1bda8],0xfdf0))
out=[]
for lo,hi,title in ((0x10a20,0x10b00,'A: libUE4 base +0x037C????'),
                    (0x11540,0x115f0,'B: final write near menu exit'),
                    (0x10cc0,0x10d10,'C: 遍历范围 write')):
    out.append("===== %s  [0x%x-0x%x] =====" % (title,lo,hi))
    for insn in insns:
        if lo<=insn.address<=hi:
            out.append("  0x%06x  %-8s %s" % (insn.address,insn.mnemonic,insn.op_str))
    out.append("")
txt=chr(10).join(out)
open(r"D:\LX\Ms\Workspace\LoveOFSzh\_analysis\windows.txt",'w',encoding='utf-8').write(txt)
print(txt)

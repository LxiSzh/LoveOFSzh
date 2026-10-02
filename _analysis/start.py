import struct
from capstone import *
from capstone.arm64 import *
path = r"D:\QQDownload\馒头呀.sh"
data = open(path,'rb').read()
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
text = data[0xfdf0:0xfdf0+0x1bda8]

print("== RELATIVE relocs into .init_array/.preinit_array ==")
for i in range(0x63f0//24):
    r_offset,r_info,r_addend = struct.unpack_from('<QQq', data, 0x1040+i*24)
    if 0x2d010 <= r_offset < 0x2d050:
        print("  off=0x%x type=%d addend=0x%x" % (r_offset, r_info & 0xffffffff, r_addend))

print()
print("== _start @ 0xfdf0 ==")
for i,insn in enumerate(md.disasm(text[:0x80], 0xfdf0)):
    print("  0x%06x  %-8s %s" % (insn.address, insn.mnemonic, insn.op_str))

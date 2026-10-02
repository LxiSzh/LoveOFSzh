import struct
from capstone import *
from capstone.arm64 import *

path = r"D:\QQDownload\馒头呀.sh"
data = open(path,'rb').read()
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True

# ---- init arrays ----
print("== preinit_array (off 0x2c010, va 0x2d010) ==")
for i in range(0,0x10,8):
    print("  0x%x" % struct.unpack_from('<Q', data, 0x2c010+i)[0])
print("== init_array (off 0x2c020, va 0x2d020) ==")
for i in range(0,0x20,8):
    v=struct.unpack_from('<Q', data, 0x2c020+i)[0]
    print("  0x%x" % v)
print("== fini_array ==")
for i in range(0,0x10,8):
    print("  0x%x" % struct.unpack_from('<Q', data, 0x2c040+i)[0])

# ---- PLT map ----
dynstr = data[0xd3c:0xd3c+0x2fd]
def s(o):
    e=dynstr.find(b'\0',o); return dynstr[o:e].decode('latin1')
plt_map={}
for i in range(0x678//24):
    r_offset,r_info,r_addend = struct.unpack_from('<QQq', data, 0x7430+i*24)
    sym = r_info>>32
    # dynsym name
    st_name = struct.unpack_from('<I', data, 0x348+sym*24)[0]
    plt_map[0x2bba0+32+16*i] = (s(st_name), r_offset)
print()
print("== PLT stubs (first 8) ==")
for a,(n,g) in list(plt_map.items())[:8]:
    print("  0x%x -> %s (got 0x%x)" % (a,n,g))
print("  total:", len(plt_map))
import json
json.dump({str(k):v for k,v in plt_map.items()}, open(r"D:\LX\Ms\Workspace\LoveOFSzh\_analysis\plt.json","w"))

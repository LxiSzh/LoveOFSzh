import json, struct, bisect
from capstone import *
from capstone.arm64 import *
funcs=json.load(open(r"D:\LX\Ms\Workspace\LoveOFSzh\_analysis\fy_funcs.json"))
funcs=sorted(funcs)
print("funcs:", len(funcs))
i=bisect.bisect_left(funcs, 0x3ec00)
print("func starts near 0x3ec34:", [hex(f) for f in funcs[i:i+14]])
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data=open(path,'rb').read()
md=Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
def dis(lo,n=10):
    off=lo; sz=n*4
    print("--- disasm @0x%x ---" % lo)
    for insn in md.disasm(data[lo:lo+sz], lo):
        print("   0x%06x  %-8s %s" % (insn.address,insn.mnemonic,insn.op_str))
for a in (0x3ec28,0x3ec34,0x3f0e0,0x401b0,0x42814):
    dis(a,8)

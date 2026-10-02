import json, bisect
from capstone import *
from capstone.arm64 import *
path = r"D:/QQDownload/风云国体追踪[V1.0] (1)/风云国体追踪[V1.0]/libs/arm64-v8a/libFY.so"
data = open(path,'rb').read()
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
# 1) confirm hook constants by decoding the install sequence
print("== hook-install immediate pairs (mov+movk) in sub_44458 ==")
for insn in md.disasm(data[0x44500:0x44670], 0x44500):
    o=insn.op_str
    if insn.mnemonic in ('mov','movk') and ('w9,' in o or 'w11,' in o or 'w21,' in o or 'w22,' in o):
        print("  0x%06x  %-6s %s" % (insn.address,insn.mnemonic,o))
print()
print("== DobbyHook call sites and their x0/x1/x2 ==")
for insn in md.disasm(data[0x44580:0x44670], 0x44580):
    if insn.mnemonic=='bl':
        print("  0x%06x  bl %s" % (insn.address, insn.op_str))
print()
f=json.load(open("D:/LX/Ms/Workspace/LoveOFSzh/_analysis/fy_funcs.json"))
f=sorted(f)
i=bisect.bisect_right(f,0x443e4)-1
print("nearest eh_frame func <= 0x443e4: 0x%x  (next 0x%x)  exact=%s" % (f[i], f[i+1] if i+1<len(f) else 0, f[i]==0x443e4))
for a in (0x443e4,0x3ec34,0x3f0e0,0x3f21c,0x3f424,0x401b0,0x42814):
    j=bisect.bisect_right(f,a)-1
    print("  0x%06x -> func 0x%x  size ~%d" % (a, f[j], (f[j+1]-f[j]) if j+1<len(f) else 0))

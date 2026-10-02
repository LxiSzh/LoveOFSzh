import struct, json
from capstone import *
from capstone.arm64 import *
path = r"D:\QQDownload\馒头呀.sh"
data = open(path,'rb').read()
md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=True
insns=list(md.disasm(data[0xfdf0:0xfdf0+0x1bda8],0xfdf0))
byaddr={i.address:i for i in insns}

dynstr=data[0xd3c:0xd3c+0x2fd]
def s(o):
    e=dynstr.find(b'\0',o); return dynstr[o:e].decode('latin1')
plt={}
for i in range(0x678//24):
    r_offset,r_info,r_addend=struct.unpack_from('<QQq',data,0x7430+i*24)
    st_name=struct.unpack_from('<I',data,0x348+(r_info>>32)*24)[0]
    plt[0x2bba0+32+16*i]=s(st_name)

import bisect
starts=[i.address for i in insns if i.mnemonic=='bti' and i.op_str=='c']
def func_of(a):
    i=bisect.bisect_right(starts,a)-1
    return starts[i] if i>=0 else None

want={'popen','pclose','ioctl','stat','fopen','__system_property_get','signal','exit','abort','opendir','readdir','fscanf','scanf','usleep','__open_2'}
calls={}
for insn in insns:
    if insn.mnemonic=='bl' and insn.operands and insn.operands[0].type==ARM64_OP_IMM:
        t=insn.operands[0].imm
        if t in plt and plt[t] in want:
            calls.setdefault(plt[t],[]).append((insn.address,func_of(insn.address)))
for k in sorted(calls):
    print("%-22s %d sites" % (k,len(calls[k])))
    print("   en func: %s" % ", ".join(sorted(set("0x%x"%f for _,f in calls[k]))))

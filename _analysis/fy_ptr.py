import struct
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()
for name,val in (('DobbyHook',0x73a1cc),('DobbySymbolResolver',0x73b40c),('DobbyCodePatch',0x73d9b0)):
    hits=[]
    for off in range(0,len(data)-8):
        if struct.unpack_from('<Q',data,off)[0]==val: hits.append(off)
    print("%-22s 8-byte ptr hits: %s" % (name,[hex(h) for h in hits]))
print()
print("== .rela.dyn entries with these addends ==")
for i in range(0xc528//24):
    off=0x2af18+i*24
    r_offset,r_info,r_addend=struct.unpack_from('<QQq',data,off)
    if r_addend in (0x73a1cc,0x73b40c,0x73d9b0):
        print("   r_offset=0x%x type=%d addend=0x%x" % (r_offset, r_info & 0xffffffff, r_addend))
print()
print("== .rela.plt (external calls) ==")
for i in range(0x2c70//24):
    off=0x37440+i*24
    r_offset,r_info,r_addend=struct.unpack_from('<QQq',data,off)
    sym=r_info>>32
    st_name=struct.unpack_from('<I',data,0x4470+sym*24)[0]
    dynstr=data[0x11178:0x11178+0x18c28]
    e=dynstr.find(b'\0',st_name)
    nm=dynstr[st_name:e].decode('latin1','replace')
    if nm in ('DobbyHook','DobbyCodePatch','DobbySymbolResolver'):
        print("   plt%d got=0x%x %s" % (i,r_offset,nm))

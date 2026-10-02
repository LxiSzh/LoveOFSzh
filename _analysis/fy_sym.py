import struct, collections
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()
print("== .comment ==")
print(data[0xca8110:0xca8110+0x1e0])
print()
print("== .note.android.ident ==")
print(data[0xca1acc:0xca1acc+0x98])
print()
print("== build-id ==")
print(data[0x200:0x200+0x24].hex())
print()
symsym_off, sym_size, sym_ent = 0x4470, 0xcd08, 24
dynstr_off, dynstr_size = 0x11178, 0x18c28
dynstr = data[dynstr_off:dynstr_off+dynstr_size]
def s(o):
    e=dynstr.find(b'\0',o)
    return dynstr[o:e].decode('latin1','replace') if 0<=o<len(dynstr) else '<oob>'
n=sym_size//sym_ent
STT={0:'NOTYPE',1:'OBJECT',2:'FUNC',3:'SECTION',4:'FILE',6:'TLS'}
undef=[]; defs=[]
for i in range(n):
    o=symsym_off+i*sym_ent
    st_name,st_info,st_other,st_shndx,st_value,st_size=struct.unpack_from('<IBBHQQ',data,o)
    name=s(st_name)
    if st_shndx==0:
        undef.append(name)
    else:
        defs.append((name, st_value, st_size))
print("== dynsym total %d : undef %d, defined %d ==" % (n,len(undef),len(defs)))
print()
print("== UNDEFINED imports (unique, sorted) ==")
for u in sorted(set(undef)):
    if u: print("   ", u)
print()
print("== .init_array ==")
# .init_array off 0xca1fe8 size 0x28 -> 5 entries
for i in range(0,0x28,8):
    print("   0x%x" % struct.unpack_from('<Q',data,0xca1fe8+i)[0])

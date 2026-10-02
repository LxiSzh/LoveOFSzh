import struct, re

path = r"D:\QQDownload\馒头呀.sh"
data = open(path,'rb').read()

# .dynsym off 0x348 size 0x6a8 entsize 24 ; .dynstr off 0xd3c size 0x2fd
sym_off, sym_size, sym_ent = 0x348, 0x6a8, 24
str_off, str_size = 0xd3c, 0x2fd
dynstr = data[str_off:str_off+str_size]
def s(o):
    if o >= len(dynstr): return "<oob>"
    e = dynstr.find(b'\0', o)
    return dynstr[o:e].decode('latin1')

STT = {0:'NOTYPE',1:'OBJECT',2:'FUNC',3:'SECTION',4:'FILE',6:'TLS'}
n = sym_size//sym_ent
imports=[]
print("== .dynsym (%d entries) ==" % n)
for i in range(n):
    o = sym_off + i*sym_ent
    st_name, st_info, st_other, st_shndx, st_value, st_size = struct.unpack_from('<IBBHQQ', data, o)
    name = s(st_name)
    t = STT.get(st_info & 0xf, st_info & 0xf)
    print("%3d %-8s bind=%-2d ndx=%-5d val=0x%-8x size=%-6d %s" % (i, t, st_info>>4, st_shndx, st_value, st_size, name))
    if st_shndx == 0 and name: imports.append(name)
print()
print("== UNDEFINED imports (%d) ==" % len(imports))
for x in imports: print(" ", x)

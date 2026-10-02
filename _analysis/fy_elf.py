import struct, math, collections
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()
print("size", len(data), hex(len(data)))
e_type,e_machine,e_version,e_entry,e_phoff,e_shoff,e_flags,e_ehsize,e_phentsize,e_phnum,e_shentsize,e_shnum,e_shstrndx = struct.unpack_from('<HHIQQQIHHHHHH', data, 16)
print("type=%d machine=0x%x entry=0x%x phoff=%d phnum=%d shoff=%d shnum=%d shstrndx=%d" % (e_type,e_machine,e_entry,e_phoff,e_phnum,e_shoff,e_shnum,e_shstrndx))
PT={0:'NULL',1:'LOAD',2:'DYNAMIC',3:'INTERP',4:'NOTE',6:'PHDR',7:'TLS',0x6474e550:'GNU_EH_FRAME',0x6474e551:'GNU_STACK',0x6474e552:'GNU_RELRO',0x6474e553:'GNU_PROPERTY'}
print()
print("== Program headers ==")
for i in range(e_phnum):
    off=e_phoff+i*e_phentsize
    p_type,p_flags,p_offset,p_vaddr,p_paddr,p_filesz,p_memsz,p_align=struct.unpack_from('<IIQQQQQQ',data,off)
    print("[%d] %-14s flags=%d off=0x%x vaddr=0x%x filesz=0x%x memsz=0x%x" % (i,PT.get(p_type,hex(p_type)),p_flags,p_offset,p_vaddr,p_filesz,p_memsz))
ST={0:'NULL',1:'PROGBITS',2:'SYMTAB',3:'STRTAB',4:'RELA',5:'HASH',6:'DYNAMIC',7:'NOTE',8:'NOBITS',9:'REL',11:'DYNSYM',14:'INIT_ARRAY',15:'FINI_ARRAY',16:'PREINIT_ARRAY',17:'GROUP',18:'SYMTAB_SHNDX',19:'RELR'}
secs=[]
for i in range(e_shnum):
    off=e_shoff+i*e_shentsize
    secs.append(struct.unpack_from('<IIQQQQIIQQ',data,off))
shstr=secs[e_shstrndx]; tab=data[shstr[4]:shstr[4]+shstr[5]]
def nm(o):
    e=tab.find(b'\0',o); return tab[o:e].decode('latin1')
print()
print("== Section headers ==")
for i,s in enumerate(secs):
    print("[%2d] %-24s %-12s addr=0x%-9x off=0x%-9x size=0x%-8x entsize=%d" % (i,nm(s[0]),ST.get(s[1],hex(s[1])),s[3],s[4],s[5],s[9]))
def ent(b):
    if not b: return 0.0
    c=collections.Counter(b); n=len(b)
    return -sum((v/n)*math.log2(v/n) for v in c.values())
print()
print("whole-file entropy: %.4f" % ent(data))
print("UPX:", data.find(b'UPX!'), "| gzip:", data.find(b'\x1f\x8b'), "| zip:", data.find(b'PK\x03\x04'))

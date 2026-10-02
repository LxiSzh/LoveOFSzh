import struct, sys, collections

path = r"D:\QQDownload\馒头呀.sh"
data = open(path,'rb').read()
print("size", len(data))

e_ident = data[:16]
print("magic", e_ident[:4].hex(), "class", e_ident[4], "data", e_ident[5], "osabi", e_ident[7])
e_type, e_machine, e_version, e_entry, e_phoff, e_shoff, e_flags, e_ehsize, e_phentsize, e_phnum, e_shentsize, e_shnum, e_shstrndx = struct.unpack_from('<HHIQQQIHHHHHH', data, 16)
print("type=%d machine=0x%x entry=0x%x phoff=%d shoff=%d flags=0x%x phentsize=%d phnum=%d shentsize=%d shnum=%d shstrndx=%d" % (e_type,e_machine,e_entry,e_phoff,e_shoff,e_flags,e_phentsize,e_phnum,e_shentsize,e_shnum,e_shstrndx))

PT = {0:'NULL',1:'LOAD',2:'DYNAMIC',3:'INTERP',4:'NOTE',5:'SHLIB',6:'PHDR',7:'TLS',0x6474e550:'GNU_EH_FRAME',0x6474e551:'GNU_STACK',0x6474e552:'GNU_RELRO',0x6474e553:'GNU_PROPERTY'}
print()
print("== Program headers ==")
for i in range(e_phnum):
    off = e_phoff + i*e_phentsize
    p_type,p_flags,p_offset,p_vaddr,p_paddr,p_filesz,p_memsz,p_align = struct.unpack_from('<IIQQQQQQ', data, off)
    print("[%d] %-14s flags=%d off=0x%x vaddr=0x%x filesz=0x%x memsz=0x%x align=0x%x" % (i,PT.get(p_type,hex(p_type)),p_flags,p_offset,p_vaddr,p_filesz,p_memsz,p_align))

ST = {0:'NULL',1:'PROGBITS',2:'SYMTAB',3:'STRTAB',4:'RELA',5:'HASH',6:'DYNAMIC',7:'NOTE',8:'NOBITS',9:'REL',10:'SHLIB',11:'DYNSYM',14:'INIT_ARRAY',15:'FINI_ARRAY',16:'PREINIT_ARRAY',17:'GROUP',18:'SYMTAB_SHNDX'}
print()
print("== Section headers ==")
secs=[]
for i in range(e_shnum):
    off = e_shoff + i*e_shentsize
    sh_name,sh_type,sh_flags,sh_addr,sh_offset,sh_size,sh_link,sh_info,sh_addralign,sh_entsize = struct.unpack_from('<IIQQQQIIQQ', data, off)
    secs.append((sh_name,sh_type,sh_flags,sh_addr,sh_offset,sh_size,sh_link,sh_info,sh_addralign,sh_entsize))

shstr = secs[e_shstrndx]
shstrtab = data[shstr[4]:shstr[4]+shstr[5]]
def nm(o):
    e = shstrtab.find(b'\0', o)
    return shstrtab[o:e].decode('latin1')

for i,s in enumerate(secs):
    print("[%2d] %-22s %-12s flags=0x%x addr=0x%x off=0x%x size=0x%x link=%d info=%d align=%d entsize=%d" % (i,nm(s[0]),ST.get(s[1],hex(s[1])),s[2],s[3],s[4],s[5],s[6],s[7],s[8],s[9]))

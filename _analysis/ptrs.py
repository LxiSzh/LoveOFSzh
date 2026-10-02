import struct
path = r"D:\QQDownload\馒头呀.sh"
data = open(path,'rb').read()

targets = {
 0x7cc3:'com.rekoo.pubgm', 0x7d64:'com.tencent.ig', 0x8a8f:'com.vng.pubgmobile',
 0x7d2c:'libUE4.so', 0x84e4:'/proc/%d/maps', 0x8503:'CheckMe', 0x952a:'/proc/%d',
 0x85d7:'gpiochip', 0x8845:'/dev', 0x92df:'ro.arch', 0x8160:'exynos9810',
 0x86a6:'Ckanri', 0x8767:'lanran', 0x88e9:'wanbai', 0x8cb7:'video188', 0x8cc3:'yptn',
 0x90d7:'libUE4.so: 0x%lx', 0x7f01:'[+] ', 0x87b5:'==========', 0x8f2e:'com.pubg.krmobile',
 0x8b6f:'%s/%s', 0x8c0a:'pixel vector[', 0x90c0:' 78+',
}
for t,nm in targets.items():
    hits=[]
    # full file 8-byte LE scan
    for off in range(0, len(data)-8):
        if struct.unpack_from('<Q', data, off)[0] == t:
            hits.append(off)
    print("%-24s vaddr=0x%x  ptr8_hits=%s" % (nm, t, [hex(h) for h in hits]))

print()
print("== .rela.dyn entries referencing those vaddrs ==")
# .rela.dyn off 0x1040 size 0x63f0, entsize 24
for off in range(0x1040, 0x1040+0x63f0, 24):
    r_offset, r_info, r_addend = struct.unpack_from('<QQq', data, off)
    if r_addend in targets:
        print("reloc at 0x%x type=%d addend=0x%x %s" % (r_offset, r_info & 0xffffffff, r_addend, targets[r_addend]))

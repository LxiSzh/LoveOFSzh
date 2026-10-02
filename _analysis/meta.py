import struct, re, collections

path = r"D:\QQDownload\馒头呀.sh"
data = open(path,'rb').read()
e_phoff,e_shoff = 64, 191176
e_phnum,e_shnum,e_shstrndx = 10,29,28

print("== .interp ==")
print(repr(data[0x270:0x270+0x15]))
print()
print("== .note.android.ident ==")
print(data[0x288:0x288+0x98])
print()
print("== build-id ==")
print(data[0x320:0x320+0x24].hex())
print()
print("== .comment ==")
print(data[0x2e878:0x2e878+0x134])
print()
print("== .data (0x68 bytes) ==")
print(data[0x2e810:0x2e810+0x68].hex())

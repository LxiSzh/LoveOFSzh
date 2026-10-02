import re
path = r"D:\QQDownload\馒头呀.sh"
data = open(path,'rb').read()
lines=[]
def cstr(a):
    e=data.find(b'\0',a)
    return data[a:e].decode('utf-8','replace')
# known string starts (from earlier scan) that are banner-related
for a in (0x7aba,0x7fc5,0x8312,0x8df1,0x91b5,0x9544):
    lines.append("== 0x%06x ==" % a)
    lines.append(cstr(a))
    lines.append("")
open(r"D:\LX\Ms\Workspace\LoveOFSzh\_analysis\banner.txt",'w',encoding='utf-8').write(chr(10).join(lines))
print("ok")

import re
path = r"D:\QQDownload\馒头呀.sh"
data = open(path,'rb').read()

out=[]
for m in re.finditer(rb'[\x20-\x7e]{4,}', data):
    out.append((m.start(), m.group().decode('latin1')))
print("total strings:", len(out))
with open(r"D:\LX\Ms\Workspace\LoveOFSzh\_analysis\strings.txt","w",encoding="utf-8") as f:
    for off,s in out:
        f.write("%08x  %s\n" % (off,s))
print("written")

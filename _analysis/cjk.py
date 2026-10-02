import re, json
path = r"D:\QQDownload\馒头呀.sh"
data = open(path,'rb').read()
out=[]
for m in re.finditer(rb'[\x20-\x7e\xc2-\xf4][\x20-\x7e\x80-\xbf\xc2-\xf4]{3,}', data):
    b=m.group()
    try: s=b.decode('utf-8')
    except: continue
    if re.search(r'[\u4e00-\u9fff]', s):
        out.append((m.start(), s))
with open(r"D:\LX\Ms\Workspace\LoveOFSzh\_analysis\cjk.txt","w",encoding="utf-8") as f:
    for a,s in out:
        f.write("%06x\t%s\n" % (a, s.replace("\n","\\n")))
print("cjk strings:", len(out))

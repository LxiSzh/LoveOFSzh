import re
path = r"D:\QQDownload\馒头呀.sh"
data = open(path,'rb').read()
# box-drawing / block chars in UTF-8: U+2500-U+257F (e2 94 80..), U+2580-U+259F (e2 96 80..)
pat = re.compile(rb'(?:[\xe2][\x94-\x96][\x80-\xbf]|[\x20-\x7e]){8,}')
out=[]
for m in pat.finditer(data):
    try: t=m.group().decode('utf-8')
    except: continue
    if any(0x2500<=ord(c)<=0x259f for c in t):
        out.append((m.start(), t))
for a,t in out:
    print("0x%06x" % a)
    print(t)
    print('-'*40)

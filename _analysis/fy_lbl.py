path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()
lo,hi=0x740cd0,0x740ea0
blob=data[lo:hi]
i=lo
out=[]
while i<hi:
    e=data.find(b'\x00', i, hi)
    if e<0: break
    if e>i:
        try:
            s=data[i:e].decode('utf-8')
            if s.strip(): out.append((i,s))
        except: pass
    i=e+1
for a,s in out:
    print("0x%06x  %r" % (a,s))
print()
print("total:",len(out))

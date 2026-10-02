p=r'D:\\LX\\Ms\\Workspace\\LoveOFSzh\\_analysis\\fy_dec.py'
s=open(p,encoding='utf-8').read()
s=s.replace(chr(10)+'print("decoded hidden labels:", len(res))', chr(10)+'o=open(r"D:\\\\LX\\\\Ms\\\\Workspace\\\\LoveOFSzh\\\\_analysis\\\\fy_hidden.txt","w",encoding="utf-8")'+chr(10)+'o.write("decoded hidden labels: %d"%len(res)+chr(10))')
s=s.replace("    print(\"  init@0x%06x  buf=0x%x  src=0x%x  ->  %s\" % (a,dest or 0,src,t))", "    o.write(\"  init@0x%06x  buf=0x%x  src=0x%x  ->  %s\" % (a,dest or 0,src,t)+chr(10))\no.close()")
open(p,'w',encoding='utf-8').write(s)
print('patched')
p=r'D:\\LX\\Ms\\Workspace\\LoveOFSzh\\_analysis\\fy_menu.py'
s=open(p,encoding='utf-8').read()
s=s.replace('for a,s in sorted(((k,v) for k,v in addr.items() if v>0), key=lambda kv:kv[1]):','for s,a in sorted(((k,v) for k,v in addr.items() if v>0), key=lambda kv:kv[1]):')
open(p,'w',encoding='utf-8').write(s)
print('patched')
b=open(r'D:\\LX\\Ms\\Workspace\\LoveOFSzh\\_analysis\\functions.md','rb').read()
print(repr(b[150:340]))
print()
print('NUL count:', b.count(bytes([0])))
import re
for m in list(re.finditer(bytes([0]), b))[:5]:
    i=m.start(); print(i, repr(b[max(0,i-60):i+10]))
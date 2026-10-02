
import re
p = r'D:\\LX\\Ms\\Workspace\\LoveOFSzh\\_analysis\\fnmap.py'
src = open(p, encoding='utf-8').read()
src = src.replace(
  "    disp = ' / '.join(x.replace(chr(10),' ')[:24] for x in strs)",
  "    sanit = lambda t: re.sub(r'[\\x00-\\x1f\\x7f]','',t)\\n    disp = ' / '.join(sanit(x)[:24] for x in strs)"
)
src = src.replace("import struct, bisect, collections", "import struct, bisect, collections, re")
open(p,'w',encoding='utf-8').write(src)
print("patched")

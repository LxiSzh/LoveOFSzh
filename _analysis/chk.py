b=open(r'D:\\LX\\Ms\\Workspace\\LoveOFSzh\\_analysis\\functions.md','rb').read()
print('len',len(b))
bad=[(i,x) for i,x in enumerate(b) if x<0x20 and x not in (0x0a,0x0d,0x09)]
print('control bytes:', bad[:20], 'count', len(bad))
try:
    b.decode('utf-8'); print('valid utf-8')
except Exception as e: print('utf8 error', e)
print('has NUL:', b.find(b'\\x00'))
import collections
print('non-ascii sample:', sorted(set(x for x in b if x>127))[:20])
print('head:', b[:120])
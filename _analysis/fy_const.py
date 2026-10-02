import struct
path = r"D:/QQDownload/风云国体追踪[V1.0] (1)/风云国体追踪[V1.0]/libs/arm64-v8a/libFY.so"
data = open(path,'rb').read()
print("== float constants used by aim math ==")
for a in (0x740b40,0x740b44,0x740b48,0x740b4c,0x740b50):
    f=struct.unpack_from('<f',data,a)[0]
    print("  0x%x  f32 = %.6f" % (a,f))
print()
print("== strings around 'Head' (0x9ce45b) ==")
lo,hi=0x9ce440,0x9ce4b0
i=lo
while i<hi:
    e=data.find(b'\x00',i,hi)
    if e<0: break
    if e>i:
        try:
            s=data[i:e].decode('utf-8')
            if s.strip() and all(32<=ord(c)<127 for c in s): print("  0x%06x  %r" % (i,s))
        except: pass
    i=e+1
print()
print("== other FName-ish literals referenced near aim code (bone names) ==")
import re
for m in re.finditer(rb'(?:Head|Neck|Chest|Spine|Pelvis|Root|Foot|Hand|Bone|Socket)[A-Za-z_]*', data):
    if 0x9ce000 <= m.start() <= 0x9cf000:
        print("  0x%06x  %s" % (m.start(), m.group().decode()))

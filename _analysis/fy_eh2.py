import struct, json
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()
hdr_off, hdr_size = 0xacfa4c, 0x311f4
ver=hdr_off
version=data[hdr_off]; eh_frame_ptr_enc=data[hdr_off+1]; fde_count_enc=data[hdr_off+2]; table_enc=data[hdr_off+3]
def rd(off, enc):
    fmt = enc & 0x0f
    if fmt==0x00: return 0, off
    if fmt==0x01:
        r=0; sh=0
        while True:
            b=data[off]; off+=1; r |= (b&0x7f)<<sh; sh+=7
            if not (b&0x80): break
        return r, off
    if fmt==0x02: return struct.unpack_from('<H',data,off)[0], off+2
    if fmt==0x03: return struct.unpack_from('<I',data,off)[0], off+4
    if fmt==0x04: return struct.unpack_from('<Q',data,off)[0], off+8
    if fmt==0x09: 
        v=data[off]; return (v-256 if v>127 else v), off+1
    if fmt==0x0a: return struct.unpack_from('<h',data,off)[0], off+2
    if fmt==0x0b: return struct.unpack_from('<i',data,off)[0], off+4
    raise ValueError(hex(fmt))
p = hdr_off+4
fld = p
v, p = rd(p, eh_frame_ptr_enc)
eh_frame_ptr = fld + v    # pcrel from the field
print("eh_frame_ptr = 0x%x (expect 0xb00c40)" % eh_frame_ptr)
cnt, p = rd(p, fde_count_enc)
print("fde_count =", cnt)
base = p    # datarel base = vaddr of table start  (file off == vaddr)
print("table base vaddr = 0x%x" % base)
ents=[]
for i in range(cnt):
    a, p = rd(p, table_enc)
    b, p = rd(p, table_enc)
    app = table_enc & 0x70
    if app in (0x10,0x30): a += base; b += base
    ents.append((a,b))
funcs=sorted(set(a for a,_ in ents))
print("functions:", len(funcs))
print("min=0x%x max=0x%x" % (min(funcs),max(funcs)))
for hook in (0x42814,0x3ec34,0x3f0e0,0x3f21c,0x3f424,0x401b0,0x44458,0x44684):
    print("  0x%06x in funcs: %s" % (hook, hook in set(funcs)))
json.dump(funcs, open(r"D:\LX\Ms\Workspace\LoveOFSzh\_analysis\fy_funcs.json",'w'))
# sizes of the hook functions
s=set(funcs)
for addr in (0x3ec34,0x3f0e0,0x3f21c,0x3f424,0x401b0,0x42814,0x44458):
    import bisect
    i=bisect.bisect_right(funcs, addr)-1
    nxt = funcs[i+1] if i+1<len(funcs) else None
    print("  func 0x%x size ~%d bytes" % (funcs[i] if funcs[i]==addr else addr, (nxt-addr) if nxt else 0))

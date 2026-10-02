import struct
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()
hdr_off, hdr_size = 0xacfa4c, 0x311f4
h = data[hdr_off:hdr_off+32]
print("eh_frame_hdr head:", h[:16].hex())
ver=h[0]; eh_frame_ptr_enc=h[1]; fde_count_enc=h[2]; table_enc=h[3]
print("version=%d eh_frame_ptr_enc=0x%x fde_count_enc=0x%x table_enc=0x%x" % (ver,eh_frame_ptr_enc,fde_count_enc,table_enc))

def read_enc(data, off, enc, base):
    fmt = enc & 0x0f
    if fmt==0x00: return 0, off
    if fmt==0x01:  # uleb128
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

def apply(enc, val, here, base):
    if enc & 0x70:
        app = enc & 0x70
        if app==0x10: return base + val          # pcrel
        if app==0x30: return base + val          # datarel
        if app==0x50: return val                 # indirect? (absolute)
    return val

p = hdr_off+4
# eh_frame_ptr
v, p = read_enc(data, p, eh_frame_ptr_enc, 0)
eh_frame_ptr = apply(eh_frame_ptr_enc, v, hdr_off+4, hdr_off+4) if (eh_frame_ptr_enc & 0x70)==0x10 else v
print("eh_frame_ptr field=0x%x" % v)
cnt, p = read_enc(data, p, fde_count_enc, 0)
print("fde_count=%d" % cnt)
base = p
entries=[]
for i in range(cnt):
    loc, p = read_enc(data, p, table_enc, base)
    fn,  p = read_enc(data, p, table_enc, base)
    if (table_enc & 0x70)==0x10:
        loc = base + loc; fn = base + fn
    entries.append((loc,fn))
print("parsed entries:", len(entries))
funcs=sorted(set(l for l,_ in entries))
print("first 5 funcs:", [hex(f) for f in funcs[:5]])
print("min=0x%x max=0x%x" % (min(funcs),max(funcs)))
import json
json.dump(funcs, open(r"D:\LX\Ms\Workspace\LoveOFSzh\_analysis\fy_funcs.json",'w'))

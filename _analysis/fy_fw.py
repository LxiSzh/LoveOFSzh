import struct, re, collections
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()
dynstr_off, dynstr_size = 0x11178, 0x18c28
dynstr = data[dynstr_off:dynstr_off+dynstr_size]
symsym_off, sym_size, sym_ent = 0x4470, 0xcd08, 24
def s(o):
    e=dynstr.find(b'\0',o)
    return dynstr[o:e].decode('latin1','replace') if 0<=o<len(dynstr) else ''
defs=[]
for i in range(sym_size//sym_ent):
    o=symsym_off+i*sym_ent
    st_name,st_info,st_other,st_shndx,st_value,st_size=struct.unpack_from('<IBBHQQ',data,o)
    if st_shndx!=0: defs.append((s(st_name), st_value, st_size))

# known framework markers
markers = ['ImGui','imgui','Dobby','dobby','KittyMemory','Kitty','And64InlineHook','InlineHook','Substrate','substrate',
 'Xhook','xhook','bhook','MinHook','frida','Frida','Il2Cpp','il2cpp','Unity','unity','mono','Mono','lua','Lua',
 'nlohmann','freetype','FT_','sol2','imgui_','MyHook','Hook','hook','ESP','esp','Aimbot','aimbot','Menu','menu']
cnt=collections.Counter()
for name,_,_ in defs:
    for m in markers:
        if m in name: cnt[m]+=1
print("== framework markers in DEFINED symbols ==")
for m,c in cnt.most_common(40):
    print("  %-18s %d" % (m,c))

print()
print("== defined symbols: top-level namespace/prefix counts ==")
pref=collections.Counter()
for name,_,_ in defs:
    p = name[3:] if name.startswith('_ZN') else name
    # take up to first :: or first 12 chars
    p = re.split(r'[0-9]{1,3}', p)[0][:14] if p.startswith('_ZN') else p[:14]
    pref[p]+=1
for p,c in pref.most_common(35):
    print("  %-18s %d" % (p,c))

print()
print("== sample defined (non-libc++, non-mangled-std) ==")
shown=0
for name,val,sz in defs:
    if re.match(r'^(_Z|__|std|DW|_Unwind|typeinfo|vtable|VTT|guard|construction|non-virtual|virtual|thread-local|covariant)', name): continue
    print("  0x%-8x %6d  %s" % (val,sz,name))
    shown+=1
    if shown>=120: break

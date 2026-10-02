import numpy as np, struct, collections
path = r"D:\QQDownload\风云国体追踪[V1.0] (1)\风云国体追踪[V1.0]\libs\arm64-v8a\libFY.so"
data = open(path,'rb').read()
menu = ['##左侧菜单标题','##绘制','##追踪','##内存','##设置',
        '绘制人数','绘制射线','绘制骨骼','绘制血量','绘制距离','绘制信息','绘制盒子','隐藏人机',
        '路飞状态','路飞提醒','剩余人数','忽略倒地',
        '函数设置','目标设置','功能设置','枪械射速','射速调节',
        '保存配置','加载配置']
addr={}
for s in menu:
    b=s.encode('utf-8')
    i=data.find(b+b'\x00')
    if i<0:
        # try as substring of a longer string
        i=data.find(b)
    addr[s]=i
    print("%-16s 0x%x" % (s,i))
print()
TEXT_OFF=0x3be70; TEXT_VA=0x3be70; TEXT_SIZE=0x70496c
words=np.frombuffer(data[TEXT_OFF:TEXT_OFF+TEXT_SIZE], dtype='<u4')
is_adrp=(words & 0x9F000000)==0x90000000
idxs=np.nonzero(is_adrp)[0]
tgt={v:k for k,v in addr.items() if v>0}
res=collections.defaultdict(list)
for i in idxs:
    i=int(i); ins=int(words[i]); rd=ins&0x1F
    immlo=(ins>>29)&3; immhi=(ins>>5)&0x7FFFF
    imm=(immhi<<2)|immlo
    if imm&(1<<20): imm-=1<<21
    page=(TEXT_VA+i*4 & ~0xFFF)+(imm<<12)
    for j in (1,2,3,4):
        if i+j>=len(words): break
        w2=int(words[i+j])
        if (w2 & 0xFF800000)==0x91000000 and ((w2>>5)&0x1F)==rd:
            sh=(w2>>22)&1
            t=page+(((w2>>10)&0xFFF)<<(12 if sh else 0))
            if t in tgt: res[t].append(TEXT_VA+i*4)
            break
        if (w2 & 0xFFC00000)==0xF9400000 and ((w2>>5)&0x1F)==rd:
            t=page+((w2>>10)&0xFFF)*8
            if t in tgt: res[t].append(TEXT_VA+i*4)
            break
print("== xrefs to menu strings ==")
for s,a in sorted(((k,v) for k,v in addr.items() if v>0), key=lambda kv:kv[1]):
    v=res.get(a,[])
    print("  %-16s 0x%x : refs %s" % (s,a,[hex(x) for x in sorted(v)[:10]]))

import hashlib
files = {
 'libFY.so': r'D:\\QQDownload\\风云国体追踪[V1.0] (1)\\风云国体追踪[V1.0]\\libs\\arm64-v8a\\libFY.so',
 'inject1': r'D:\\QQDownload\\风云国体追踪[V1.0] (1)\\风云国体追踪[V1.0]\\inject\\arm64-v8a\\inject1',
 'inject2': r'D:\\QQDownload\\风云国体追踪[V1.0] (1)\\风云国体追踪[V1.0]\\inject\\arm64-v8a\\inject2',
}
for k,p in files.items():
    b=open(p,'rb').read()
    print('%-10s size=%-9d md5=%s' % (k,len(b),hashlib.md5(b).hexdigest()))
    print('%-10s sha256=%s' % ('',hashlib.sha256(b).hexdigest()))
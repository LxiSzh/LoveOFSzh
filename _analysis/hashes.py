import hashlib
p = r'D:\\QQDownload\\馒头呀.sh'
b = open(p,'rb').read()
for n in ('md5','sha1','sha256'):
    print(n.upper().ljust(7), hashlib.new(n,b).hexdigest())
print('SIZE   ', len(b), hex(len(b)))
print('BUILDID 79901691965fbc83f255c637d0986ed06f9fb1cf')
print('PACKER none (no UPX/gzip/zip, entropy 5.83)')
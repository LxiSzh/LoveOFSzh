import math, re, collections
path = r"D:\QQDownload\馒头呀.sh"
data = open(path,'rb').read()

def ent(b):
    if not b: return 0.0
    c = collections.Counter(b)
    n = len(b)
    return -sum((v/n)*math.log2(v/n) for v in c.values())

# whole file entropy
print("file entropy: %.4f" % ent(data))
print("file size 0x%x" % len(data))

# section-aware blocks
print()
print("per-512-byte block entropy in .rodata (0x7aa8-0xb3b0):")
for off in range(0x7aa8, 0xb3b0, 512):
    print("  0x%06x  %.4f" % (off, ent(data[off:off+512])))

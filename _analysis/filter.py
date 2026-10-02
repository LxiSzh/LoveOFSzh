import re
lines=open(r"D:\LX\Ms\Workspace\LoveOFSzh\_analysis\xrefs.txt",encoding="utf-8").read().splitlines()
seen=set()
for l in lines:
    s=l.split("  ",3)
    try: s=re.split(r'\s+', l.strip(), 3)
    except: continue
    addr,sec,va,rep = s[0],s[1],s[2],s[3] if len(s)>3 else ""
    if rep in ("None","\'\'") or not rep: continue
    # skip libc++abi mangled demangler classes
    if "itanium_demangle" in rep or "__cxxabiv" in rep: continue
    if (rep,sec) in seen: continue
    seen.add((rep,sec))
    print(l)

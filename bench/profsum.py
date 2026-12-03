import json,sys,re
for f in sys.argv[1:]:
    for l in open(f,encoding='utf8',errors='replace'):
        m=re.search(r'\[bench\] (\{.*\})',l)
        if not m: continue
        d=json.loads(m.group(1))
        if 'parts' in d:
            print(f"== {d['scene']}: cpu {d['cpuTotalMs']:.3f} gpu {d['gpuTotalMs']:.3f}")
            for p in d['parts']: print(f"   {p['part']:34s} cpu {p['cpuMs']:7.3f}  gpu {p['gpuMs']:7.3f}")
        elif 'avgFps' in d:
            print(f"## {d['scene']}: avg {d.get('avgFps')} low {d.get('low1Fps')} ms {d.get('avgMs')}")

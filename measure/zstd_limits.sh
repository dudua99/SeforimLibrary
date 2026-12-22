#!/usr/bin/env bash
# zstd --patch-from limits on synthetic, incompressible files (like quantized vectors). Usage: zstd_limits.sh WORKDIR
set -u; cd "$1"; zstd --version
mk(){ python3 -I - "$1" "$2" <<'P'
import os,sys,random
n=int(sys.argv[1]); r=random.Random(3); B=1<<20
with open("old","wb") as a, open("new","wb") as b:
    for i in range(n):
        d=r.randbytes(B); a.write(d)
        if i%200==7: d=d[:500000]+r.randbytes(3000)+d[500000:]   # an insertion: everything after it shifts
        b.write(d)
P
}
for mib in ${2:-1500 3000}; do mk $mib x; echo "== $mib MiB"
  /usr/bin/env time -f 'encode %es rss %MKB' zstd -q -f -T4 -3 --long=31 --patch-from=old new -o d.zst; echo "exit $?"
  [ -s d.zst ] && { stat -c 'delta %s bytes' d.zst; /usr/bin/env time -f 'decode %es rss %MKB' zstd -q -d -f --long=31 --patch-from=old d.zst -o out; cmp out new && echo identical; }
  rm -f d.zst out; done; rm -f old new

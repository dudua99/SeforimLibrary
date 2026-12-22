#!/usr/bin/env python3
"""Per-release upload seconds, bytes and rate by asset class, from createdAt/updatedAt in
release-manifest.json history. Overlapping uploads in one class are merged into wall time.
Usage: upload_times.py REPO REF [min_version]"""
import json,subprocess,sys,re
from datetime import datetime as D
repo,ref=sys.argv[1:3]; mn=int(sys.argv[3]) if len(sys.argv)>3 else 38
git=lambda *a:subprocess.run(["git","-C",repo,*a],check=True,capture_output=True,text=True).stdout
R={}
for c in reversed(git("log","--format=%H",ref,"--","release-manifest.json").split()):
    m=json.loads(git("show",f"{c}:release-manifest.json"))
    for a in (m.get("latest") or {}).get("assets",[]): R.setdefault(a["url"].split("/")[-2],{})[a["name"]]=a
K=[("index",r"otzaria-library-index"),("buildstate",r"buildstate"),("full DB",r"^seforim.*\.db\.zst"),("patches",r"^patch-")]
t=lambda s:D.fromisoformat(s.replace("Z","+00:00")).timestamp()
sums={}
for tag in sorted(R,key=lambda x:x.split("-")[1]):
    v=int(tag[1:].split("-")[0])
    if v<mn: continue
    print("##",tag)
    for k,rx in K:
        x=[a for a in R[tag].values() if re.search(rx,a["name"]) and not any(re.search(r,a["name"]) for q,r in K[:[q for q,_ in K].index(k)])]
        if not x: continue
        b=sum(a["size"] for a in x); iv=sorted((t(a["createdAt"]),t(a["updatedAt"])) for a in x); w=0; end=0
        for s,e in iv:
            w+=max(0,e-max(s,end)); end=max(end,e)
        print(f"  {k:10} {b/1e9:6.3f} GB {w/60:6.1f} min {b/1e6/w if w else 0:5.2f} MB/s"); sums.setdefault(k,[]).append((b,w))
    one=[a for n,a in R[tag].items() if n==f"patch-v{v-1}-v{v}.db.zst"]
    if one: print(f"  previous->this patch: {one[0]['size']/1e6:.1f} MB")

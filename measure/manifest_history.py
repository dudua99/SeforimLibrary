#!/usr/bin/env python3
"""Reads every committed version of release-manifest.json (git only, no network) and
compares release assets by the digest GitHub returned. Usage: manifest_history.py REPO REF [--full]"""
import json, subprocess, sys, collections
repo, ref = sys.argv[1:3]
def git(*a): return subprocess.run(["git","-C",repo,*a],check=True,capture_output=True,text=True).stdout
rels = {}
for c in reversed(git("log","--format=%H",ref,"--","release-manifest.json").split()):
    m = json.loads(git("show",f"{c}:release-manifest.json"))
    def walk(o):
        if isinstance(o,dict):
            if "digest" in o and "url" in o:
                rels.setdefault(o["url"].split("/")[-2],{})[o["name"]] = o   # newest commit wins
            for v in o.values(): walk(v)
        elif isinstance(o,list):
            for v in o: walk(v)
    walk(m)
seen = {}; G=1e9
for tag in sorted(rels, key=lambda t: t.split("-")[-1]):
    a = rels[tag]; tot = sum(x["size"] for x in a.values()); dup=0; dl=[]
    for n,x in sorted(a.items()):
        if x["digest"] in seen and x["size"]>0: dup+=x["size"]; dl.append((n,x["size"],seen[x["digest"]]))
    print(f"\n## {tag}: {len(a)} assets {tot/G:.3f} GB; identical digest to an earlier release: {dup/G:.4f} GB")
    for n,s,w in dl: print(f"   DUP {s:>12} {n}  <- {w[0]}/{w[1]}")
    if "--full" in sys.argv:
        for n,x in sorted(a.items(), key=lambda k:-k[1]["size"]):
            print(f"   {x['size']:>12} {x['digest'][7:19]} {x['createdAt'][5:19]} {x['updatedAt'][5:19]} {n}")
    for n,x in a.items(): seen.setdefault(x["digest"],(tag,n))

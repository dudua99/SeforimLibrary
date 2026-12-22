#!/usr/bin/env python3
"""SYNTHETIC probe (not release data): can "previous DB + row patch + VACUUM INTO" give the bytes
of a freshly built DB? Uses table definitions from the project's Database.sq.
Usage: sqlite_rebuild_probe.py Database.sq WORKDIR [lines] [links]"""
import hashlib, os, random, re, sqlite3, subprocess, sys, zlib
sq, work = sys.argv[1:3]; L=int(sys.argv[3]) if len(sys.argv)>3 else 100_000; K=int(sys.argv[4]) if len(sys.argv)>4 else 400_000
src=open(sq,encoding="utf-8").read()
T=["line","line_ref","link","link_anchor","link_coverage","version_line"]
ddl=[]
for t in T:
    ddl.append(re.search(rf"CREATE TABLE IF NOT EXISTS {t} \(.*?\n\)[^;]*;",src,re.S).group(0))
    ddl+=re.findall(rf"CREATE INDEX IF NOT EXISTS \w+ ON {t}\([^;]*;",src)
def text(i,rev=0):
    r=random.Random(i*7+rev); return zlib.compress(" ".join(r.choice(W) for _ in range(r.randint(8,60))).encode(),6)
rw=random.Random(1); W=["".join(chr(0x5d0+rw.randrange(27)) for _ in range(rw.randint(2,7))) for _ in range(20000)]
def rows(v):
    """v=1 or 2. v2: 0.5% of lines edited, 0.5% new, links 0.5% deleted and 0.7% new (stable ids)."""
    e=random.Random(5); n=L if v==1 else L+L//200
    lines=[(i,i//500,i%500,text(i,1 if v==2 and i<L and (i*2654435761)%200==0 else 0),i//40,60) for i in range(1,n+1)]
    m=K if v==1 else K+K*7//1000
    links=[]
    for i in range(1,m+1):
        if v==2 and i<=K and (i*2654435761)%200==1: continue
        r=random.Random(i); s=r.randrange(1,L+1); t=r.randrange(1,L+1)
        links.append((i,s//500,t//500,s,t,t%500,t//500,r.randrange(9),0))
    # the importer meets links in book order, not id order: new links interleave with old ones
    order=sorted(links,key=lambda x:(x[1],x[3],x[0]))
    anchors=[(l[0],0,l[0]%50,None,"א") for l in order if l[0]%2==0]
    cover=[(l[4],l[0],1) for l in order if l[0]%5==0]
    vl=[(1+(l[0]%3),l[0],l[3],60) for l in sorted(lines,key=lambda x:(x[0]%3,x[0])) if l[0]%4==0]
    ref=[(l[1],(l[0]*2654435761)%(1<<40),l[2]) for l in lines]
    return dict(line=lines,link=links,link_anchor=anchors,link_coverage=cover,version_line=vl,line_ref=ref)
COL=dict(line="id,bookId,lineIndex,content,tocEntryId,charCount")
PK=dict(line=1,link=1,link_anchor=3,link_coverage=3,version_line=2,line_ref=3)
def ins(c,t,rs,upsert=0):
    """upsert=k: ON CONFLICT(first k columns) DO UPDATE, which keeps the row's rowid, as PatchApplier does"""
    if not rs: return
    n=COL[t].split(",") if t in COL else [x[1] for x in c.execute(f"PRAGMA table_info({t})")]
    tail=""
    if upsert:
        rest=n[upsert:]; tail=f" ON CONFLICT({','.join(n[:upsert])}) DO "+("UPDATE SET "+",".join(f"{x}=excluded.{x}" for x in rest) if rest else "NOTHING")
    c.executemany(f"INSERT INTO {t}({','.join(n)}) VALUES({','.join('?'*len(n))}){tail}",rs)
def final(c,out,sort=False):
    if sort:  # canonical order of every implicit-rowid table, then compact
        for t in ("link_anchor","link_coverage","version_line"):
            info=c.execute(f"PRAGMA table_info({t})").fetchall(); pk=",".join(x[1] for x in sorted((x for x in info if x[5]),key=lambda x:x[5]))
            c.execute(f"CREATE TEMP TABLE s AS SELECT * FROM {t} ORDER BY {pk}"); c.execute(f"DELETE FROM {t}")
            c.execute(f"INSERT INTO {t} SELECT * FROM s ORDER BY rowid"); c.execute("DROP TABLE s")
    c.commit(); c.execute("ANALYZE"); c.commit()
    if os.path.exists(out): os.remove(out)
    c.execute("VACUUM INTO ?",(out,))
def build(d,out,sort=False):
    c=sqlite3.connect(":memory:"); c.execute("PRAGMA page_size=16384"); [c.execute(x) for x in ddl]
    for t in T: ins(c,t,d[t])
    final(c,out,sort); c.close()
def patched(a,b,v1,out,sort=False):
    """apply set difference by primary key, as PatchApplier does (upserts, then deletes)"""
    tmp=out+".tmp"; subprocess.run(["cp",v1,tmp],check=True); c=sqlite3.connect(tmp)
    for t in T:
        A=set(a[t]); k=PK[t]; new=set(x[:k] for x in b[t])
        up=sorted((x for x in b[t] if x not in A),key=lambda x:x[:k]); ins(c,t,up,upsert=PK[t])
        gone=[x[:k] for x in a[t] if x[:k] not in new]
        names=[x[1] for x in sorted((x for x in c.execute(f"PRAGMA table_info({t})") if x[5]),key=lambda x:x[5])]
        c.executemany(f"DELETE FROM {t} WHERE "+" AND ".join(n+"=?" for n in names),gone)
    final(c,out,sort); c.close(); os.remove(tmp)
sha=lambda p:hashlib.sha256(open(p,"rb").read()).hexdigest()
def pages(p,q):
    a,b=open(p,"rb").read(),open(q,"rb").read(); P=16384
    s={hashlib.md5(a[i:i+P]).digest() for i in range(0,len(a),P)}; n=range(0,len(b),P)
    return sum(hashlib.md5(b[i:i+P]).digest() not in s for i in n),len(n)
def zsize(p,ref=None):
    o=p+".z"; subprocess.run(["zstd","-q","-f","-T4","-19","--long=30"]+([f"--patch-from={ref}"] if ref else [])+[p,"-o",o],check=True); n=os.path.getsize(o); os.remove(o); return n
a,b=rows(1),rows(2); f=lambda n:os.path.join(work,n)
build(a,f("v1.db")); build(b,f("v2.db")); build(b,f("v2again.db")); patched(a,b,f("v1.db"),f("p2.db"))
build(a,f("v1s.db"),True); build(b,f("v2s.db"),True); patched(a,b,f("v1s.db"),f("p2s.db"),True)
mb=lambda n:f"{n/1e6:.2f} MB"
print("v2 size",mb(os.path.getsize(f("v2.db"))),"zstd -19",mb(zsize(f("v2.db"))))
print("same rows built twice: identical bytes =",sha(f("v2.db"))==sha(f("v2again.db")))
print("v1+patch+VACUUM INTO == v2:",sha(f("p2.db"))==sha(f("v2.db")),"pages not found: %d of %d"%pages(f("p2.db"),f("v2.db")))
print("same, implicit-rowid tables rewritten in PK order on both sides:",sha(f("p2s.db"))==sha(f("v2s.db")),"pages not found: %d of %d"%pages(f("p2s.db"),f("v2s.db")))
print("changed pages v1->v2: %d of %d"%pages(f("v1.db"),f("v2.db")))
print("binary delta v1 -> v2:",mb(zsize(f("v2.db"),f("v1.db"))))
print("binary delta (v1+patch) -> v2:",mb(zsize(f("v2.db"),f("p2.db"))))

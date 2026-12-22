#!/usr/bin/env bash
# Delta size of NEW against OLD for files above zstd's 2 GB --patch-from limit.
# Works window by window, so RAM stays bounded, and proves the rebuild by SHA-256.
# Run on the REAL uncompressed files (two seforim.db, two segment.oxv, two buildstate).
# Usage: window_delta_probe.sh OLD NEW WORKDIR [window MiB=512]; OLD/NEW are only read.
set -euo pipefail
old=$1 new=$2 w=$3 win=$(( ${4:-512} * 1048576 )); mkdir -p "$w"
on=$(stat -c %s "$old") nn=$(stat -c %s "$new"); total=0 i=0; start=$SECONDS
part(){ tail -c +"$(( $2 + 1 ))" "$1" | head -c "$3" || true; }   # head closing the pipe early is expected
want=$(sha256sum "$new" | cut -d' ' -f1); : > "$w/rebuilt"
while [ $(( i * win )) -lt "$nn" ]; do
  # reference = the proportional place in OLD, one window wide on each side
  c=$(awk -v i="$i" -v w="$win" -v o="$on" -v n="$nn" 'BEGIN{printf "%d", i*w*o/n}'); a=$(( c > win/2 ? c - win/2 : 0 ))
  part "$old" "$a" $(( win * 2 )) > "$w/ref"; part "$new" $(( i * win )) "$win" > "$w/cur"
  zstd -q -f -T0 -9 --long=31 --patch-from="$w/ref" "$w/cur" -o "$w/d.zst"
  zstd -q -d -c --long=31 --patch-from="$w/ref" "$w/d.zst" >> "$w/rebuilt"
  total=$(( total + $(stat -c %s "$w/d.zst") )); i=$(( i + 1 ))
done
[ "$(sha256sum "$w/rebuilt" | cut -d' ' -f1)" = "$want" ] && ok=yes || ok=NO
echo "old $on new $nn delta $total bytes ($(awk -v a="$total" -v b="$nn" 'BEGIN{printf "%.2f",100*a/b}')%) windows $i rebuilt-identical=$ok $((SECONDS-start))s"
rm -f "$w"/{ref,cur,d.zst,rebuilt}

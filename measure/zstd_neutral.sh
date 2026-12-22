#!/usr/bin/env bash
# Is -19 output independent of -T, and how fast is it here? Usage: zstd_neutral.sh FILE WORKDIR
set -eu; f=$1; w=$2; nproc; stat -c 'input %s bytes' "$f"
for t in 2 4 16; do s=$(date +%s.%N); zstd -q -f -T$t -19 "$f" -o "$w/n$t.zst"; e=$(date +%s.%N); echo "-T$t $(sha256sum "$w/n$t.zst"|cut -c1-16) $(stat -c %s "$w/n$t.zst") bytes $(echo "$e $s"|awk '{printf "%.1f",$1-$2}')s"; done
zstd -q -f --single-thread -19 "$f" -o "$w/ns.zst"; echo "single-thread $(sha256sum "$w/ns.zst"|cut -c1-16)"; rm -f "$w"/n?.zst "$w"/n16.zst

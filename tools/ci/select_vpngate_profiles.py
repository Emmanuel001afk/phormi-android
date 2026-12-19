#!/usr/bin/env python3
"""Select disposable public-feed test profiles without printing their keys or endpoints."""
import base64
import csv
import sys

source, destination = sys.argv[1:]
with open(source, encoding="utf-8-sig", newline="") as feed:
    rows = list(csv.reader(feed))
header = next((row for row in rows if row and row[0].lstrip('#') == 'HostName'), None)
if not header:
    raise SystemExit("VPNGate feed has no recognized header")
columns = {name.lstrip('#'): i for i, name in enumerate(header)}
profile_index = columns['OpenVPN_ConfigData_Base64']
score_index = columns['Score']
selected = []
for row in rows:
    if len(row) <= max(profile_index, score_index):
        continue
    try:
        config = base64.b64decode(row[profile_index], validate=True).decode('utf-8-sig')
        score = int(row[score_index])
    except (ValueError, UnicodeError):
        continue
    if '\nremote ' not in config or '<ca>' not in config:
        continue
    selected.append((score, row[profile_index]))
selected.sort(reverse=True)
if not selected:
    raise SystemExit("No public profiles were available")
with open(destination, 'w', encoding='ascii') as output:
    for _, encoded in selected[:4]:
        output.write(encoded + '\n')
print(f"Selected {min(len(selected), 4)} public test profiles (contents omitted)")

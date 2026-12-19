#!/usr/bin/env python3
"""A tiny test-only DNS server, bound exclusively to the disposable VPN address."""
import socket
import struct

ADDRESS = "10.55.0.1"
NAME = b"vpn-test.phormi.invalid"

with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as server:
    server.bind((ADDRESS, 53))
    while True:
        packet, peer = server.recvfrom(4096)
        try:
            pos = 12
            labels = []
            while packet[pos]:
                length = packet[pos]
                if length > 63:
                    raise ValueError("invalid label")
                labels.append(packet[pos + 1:pos + 1 + length])
                pos += length + 1
            pos += 1
            qtype, qclass = struct.unpack("!HH", packet[pos:pos + 4])
            question = packet[12:pos + 4]
            match = b".".join(labels).lower() == NAME and qclass == 1
            answer = match and qtype == 1
            flags = 0x8180 if match else 0x8183
            header = packet[:2] + struct.pack("!HHHHH", flags, 1, int(answer), 0, 0)
            record = b"\xc0\x0c" + struct.pack("!HHIH", 1, 1, 30, 4) + socket.inet_aton(ADDRESS) if answer else b""
            server.sendto(header + question + record, peer)
        except (IndexError, ValueError, struct.error):
            continue

#!/usr/bin/env bash
# This server is disposable and exists only on the GitHub-hosted CI runner.
set -euo pipefail
work=/tmp/phormi-openvpn-test
mkdir -p "$work"
cd "$work"
openssl req -x509 -newkey rsa:2048 -nodes -keyout ca.key -out ca.crt -subj /CN=PhormiTestCA -days 1 >/dev/null 2>&1
for side in server client; do
  openssl req -newkey rsa:2048 -nodes -keyout "$side.key" -out "$side.csr" -subj "/CN=PhormiTest${side}" >/dev/null 2>&1
done
printf 'keyUsage=digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\n' > server.ext
printf 'keyUsage=digitalSignature,keyEncipherment\nextendedKeyUsage=clientAuth\n' > client.ext
openssl x509 -req -in server.csr -CA ca.crt -CAkey ca.key -CAcreateserial -out server.crt -days 1 -extfile server.ext >/dev/null 2>&1
openssl x509 -req -in client.csr -CA ca.crt -CAkey ca.key -CAcreateserial -out client.crt -days 1 -extfile client.ext >/dev/null 2>&1
cat > server.conf <<CONFIG
port 1194
proto udp
dev tun
ca $work/ca.crt
cert $work/server.crt
key $work/server.key
dh none
topology subnet
server 10.55.0.0 255.255.255.0
server-ipv6 fd55:55::/64
push "redirect-gateway def1 ipv6"
push "dhcp-option DNS 10.55.0.1"
cipher AES-256-GCM
data-ciphers AES-256-GCM:AES-128-GCM
auth SHA256
keepalive 2 8
persist-key
persist-tun
verb 3
CONFIG
{
  printf 'client\ndev tun\nproto udp\nremote 10.0.2.2 1194\nnobind\npersist-key\npersist-tun\nremote-cert-tls server\ncipher AES-256-GCM\nauth SHA256\nverb 3\n'
  for part in ca cert key; do
    case "$part" in ca) file=ca.crt ;; cert) file=client.crt ;; key) file=client.key ;; esac
    printf '<%s>\n' "$part"
    cat "$file"
    printf '</%s>\n' "$part"
  done
} > client.ovpn
sudo mkdir -p /dev/net
if [[ ! -e /dev/net/tun ]]; then sudo mknod /dev/net/tun c 10 200; fi
sudo openvpn --config "$work/server.conf" --daemon --writepid "$work/openvpn.pid" --log "$work/openvpn.log"
# The HTTP endpoint listens only on the VPN address; an HTTP 200 proves packets used the tunnel.
for attempt in $(seq 1 30); do
  if ip -4 addr show | grep -q '10\.55\.0\.1/'; then break; fi
  sleep 1
done
ip -4 addr show | grep -q '10\.55\.0\.1/' || { cat "$work/openvpn.log"; exit 1; }
ip -6 addr show | grep -qi 'fd55:55::1/' || { cat "$work/openvpn.log"; exit 1; }
mkdir -p "$work/public"
printf "Phormi VPN test server\n" > "$work/public/index.html"
nohup python3 -m http.server 18080 --bind 10.55.0.1 --directory "$work/public" > "$work/http.log" 2>&1 &
nohup python3 -m http.server 18081 --bind fd55:55::1 --directory "$work/public" > "$work/http6.log" 2>&1 &

# The test resolver only answers a synthetic name and is reachable solely through the tunnel.
sudo nohup python3 "$GITHUB_WORKSPACE/tools/ci/vpn_test_dns.py" > "$work/dns.log" 2>&1 &
sudo nohup python3 "$GITHUB_WORKSPACE/tools/ci/vpn_test_control.py" > "$work/control.log" 2>&1 &

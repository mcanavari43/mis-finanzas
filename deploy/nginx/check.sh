#!/usr/bin/env bash
# Checks the production nginx files in this directory: assembles them into a
# throwaway nginx.conf the way the VPS does (the two conf.d files in the http
# context, the BEGIN/END block inside a server block), runs `nginx -t` on it
# and asserts the properties that matter for the multi-user instance.
#
#   bash deploy/nginx/check.sh
#
# Uses a local nginx when there is one, otherwise the nginx Docker image.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
CONF="$HERE/finanzas.omnigestion.app.conf"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

fail=0
check() { # check <description> <command...>
  local desc="$1"; shift
  if "$@"; then printf 'ok   %s\n' "$desc"; else fail=1; printf 'FAIL %s\n' "$desc"; fi
}

# The block that gets pasted into the 443 server block.
sed -n '/^# ----- BEGIN/,/^# ----- END/p' "$CONF" | sed '1d;$d' >"$WORK/block.conf"
[[ -s "$WORK/block.conf" ]] || { echo "FAIL no BEGIN/END block found in $CONF"; exit 1; }

# ---------- static properties ----------
lacks() { ! grep -Eqi -- "$2" "$1"; }   # lacks <file> <ERE>
has() { grep -Fq -- "$2" "$1"; }        # has <file> <fixed string>

# Only the log_format statement itself, with comment lines removed.
sed -n '/^log_format/,/;$/p' "$HERE/finanzas-logging.conf" >"$WORK/log_format.conf"

check "no basic auth left in the block" lacks "$WORK/block.conf" 'auth_basic|htpasswd'
check "no remember-device cookie left in the block" lacks "$WORK/block.conf" 'set-cookie|remember-this-device|mf_device'
check "the access log uses the query-free format" has "$WORK/block.conf" ' finanzas_noquery;'
# shellcheck disable=SC2016  # nginx variables, not shell expansions
check "the query-free format logs the path, not the request line" has "$WORK/log_format.conf" '$uri'
check "the query-free format never logs the query string"   lacks "$WORK/log_format.conf" '[$]request[^_]|[$]request_uri|[$]args|[$]query_string|[$]http_referer'
for header in Strict-Transport-Security X-Content-Type-Options Referrer-Policy X-Frame-Options   Permissions-Policy Content-Security-Policy; do
  check "security header $header is set at server level" grep -Eq "^    add_header $header .* always;" "$WORK/block.conf"
done
# shellcheck disable=SC2016  # nginx variables, not shell expansions
check "the proxy overwrites X-Forwarded-For" has "$WORK/block.conf" 'proxy_set_header X-Forwarded-For   $remote_addr;'
check "the general rate-limit zone is used" has "$WORK/block.conf" 'zone=finanzas_personal'
check "the sign-in rate-limit zone is used" has "$WORK/block.conf" 'zone=finanzas_auth'
check "the app is only reached on loopback port 9201" bash -c   "[[ \$(grep -c 'proxy_pass' '$WORK/block.conf') == \$(grep -c 'proxy_pass http://127.0.0.1:9201;' '$WORK/block.conf') ]]"

# ---------- nginx -t on the assembled configuration ----------
mkdir -p "$WORK/logs" "$WORK/temp"
sed "s#/var/log/nginx/#/work/logs/#g" "$WORK/block.conf" >"$WORK/block.test.conf"
cp "$HERE/finanzas-personal-ratelimit.conf" "$HERE/finanzas-logging.conf" "$WORK/"
cat >"$WORK/nginx.conf" <<NGINX
worker_processes 1;
error_log /work/logs/error.log;
pid /work/logs/nginx.pid;
events { worker_connections 16; }
http {
    include /work/finanzas-personal-ratelimit.conf;
    include /work/finanzas-logging.conf;
    client_body_temp_path /work/temp/body;
    proxy_temp_path /work/temp/proxy;
    fastcgi_temp_path /work/temp/fcgi;
    uwsgi_temp_path /work/temp/uwsgi;
    scgi_temp_path /work/temp/scgi;
    server {
        listen 8080;
        server_name finanzas.omnigestion.app;
        include /work/block.test.conf;
    }
}
NGINX

if command -v nginx >/dev/null 2>&1; then
  # Local nginx: point the /work placeholder at the real temp directory.
  real="$(cd "$WORK" && { pwd -W 2>/dev/null || pwd; })"
  sed -i "s#/work/#$real/#g" "$WORK/nginx.conf" "$WORK/block.test.conf"
  check "nginx -t accepts the assembled configuration" nginx -p "$real" -c "$real/nginx.conf" -t
else
  check "nginx -t accepts the assembled configuration (Docker)" \
    docker run --rm -v "$WORK:/work" nginx:stable-alpine nginx -p /work -c /work/nginx.conf -t
fi

((fail == 0))

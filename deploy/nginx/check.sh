#!/usr/bin/env bash
# Checks the production and staging nginx files in this directory: assembles
# them into a throwaway nginx.conf the way the VPS does (the conf.d files in the
# http context, the prod BEGIN/END block inside a server block, the staging
# server file as is), runs `nginx -t` on it and asserts the properties that
# matter for the multi-user instances (and that no vhost adds the security
# headers the app already sends).
#
#   bash deploy/nginx/check.sh
#
# Needs Docker: nginx runs from a pinned image (tag and digest).
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
CONF="$HERE/finanzas.omnigestion.app.conf"
STAGING_CONF="$HERE/staging.finanzas.omnigestion.app.conf"
STAGING_ZONES="$HERE/finanzas-staging-ratelimit.conf"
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
# The app owns these headers (SecurityConfig); if nginx added them too, browsers
# would see each one twice. Checked in both vhost files, comment lines ignored.
DEMO_CONF="$HERE/demo.finanzas.omnigestion.app.conf"
for header in Strict-Transport-Security X-Content-Type-Options Referrer-Policy X-Frame-Options Content-Security-Policy; do
  for file in "$WORK/block.conf" "$DEMO_CONF" "$STAGING_CONF"; do
    check "nginx does not add $header ($(basename "$file"))" lacks "$file" "^[[:space:]]*add_header[[:space:]]+${header}[[:space:]]"
  done
done
check "Permissions-Policy (not sent by the app) is set at server level" grep -Eq "^    add_header Permissions-Policy .* always;" "$WORK/block.conf"
check "Permissions-Policy (not sent by the app) is set in the demo" grep -Eq "^    add_header Permissions-Policy .* always;" "$DEMO_CONF"
# shellcheck disable=SC2016  # nginx variables, not shell expansions
check "the proxy overwrites X-Forwarded-For" has "$WORK/block.conf" 'proxy_set_header X-Forwarded-For   $remote_addr;'
check "the general rate-limit zone is used" has "$WORK/block.conf" 'zone=finanzas_personal'
check "the sign-in rate-limit zone is used" has "$WORK/block.conf" 'zone=finanzas_auth'
check "rejected requests are logged at warn level" has "$WORK/block.conf" 'limit_req_log_level warn;'
check "the access-log note covers rate-limit rejections" has "$HERE/finanzas-logging.conf" 'limit_req'
check "the app is only reached on loopback port 9201" bash -c   "[[ \$(grep -c 'proxy_pass' '$WORK/block.conf') == \$(grep -c 'proxy_pass http://127.0.0.1:9201;' '$WORK/block.conf') ]]"
# The public landing page at / must stay indexable: no X-Robots-Tag in the prod block (staging keeps one).
check "no X-Robots-Tag in the prod block (public landing page)" lacks "$WORK/block.conf" '^[[:space:]]*add_header[[:space:]]+X-Robots-Tag[[:space:]]'
# An add_header inside a location drops every server-level one there (Permissions-Policy).
check "no add_header inside a location (prod)" lacks "$WORK/block.conf" '^[[:space:]]{8,}add_header'

# ---------- staging: a complete port-80 server file (certbot adds TLS on the VPS) ----------
check "staging: no basic auth" lacks "$STAGING_CONF" 'auth_basic|htpasswd'
check "staging: the access log uses the query-free format" has "$STAGING_CONF" 'access_log /var/log/nginx/finanzas-staging.access.log finanzas_noquery;'
check "staging: answers only for its own host name" bash -c "[[ \$(grep -c 'server_name' '$STAGING_CONF') == 1 ]] && grep -q 'server_name staging.finanzas.omnigestion.app;' '$STAGING_CONF'"
check "staging: Permissions-Policy is set at server level" grep -Eq "^    add_header Permissions-Policy .* always;" "$STAGING_CONF"
check "staging: X-Robots-Tag noindex is set at server level" grep -Eq '^    add_header X-Robots-Tag "noindex, nofollow" always;' "$STAGING_CONF"
check "staging: no add_header inside a location" lacks "$STAGING_CONF" '^[[:space:]]{8,}add_header'
# shellcheck disable=SC2016  # nginx variables, not shell expansions
check "staging: the proxy overwrites X-Forwarded-For" has "$STAGING_CONF" 'proxy_set_header X-Forwarded-For   $remote_addr;'
check "staging: rejected requests are logged at warn level" has "$STAGING_CONF" 'limit_req_log_level warn;'
check "staging: uses its own general rate-limit zone" has "$STAGING_CONF" 'zone=finanzas_staging '
check "staging: uses its own sign-in rate-limit zone" has "$STAGING_CONF" 'zone=finanzas_staging_auth '
check "staging: never uses a production zone" lacks "$STAGING_CONF" 'zone=finanzas_(personal|auth)[ ;]'
check "staging: both zones are defined in its conf.d file" bash -c "grep -q 'zone=finanzas_staging:' '$STAGING_ZONES' && grep -q 'zone=finanzas_staging_auth:' '$STAGING_ZONES'"
check "staging: the app is only reached on loopback port 9204" bash -c   "[[ \$(grep -c 'proxy_pass' '$STAGING_CONF') -ge 1 && \$(grep -c 'proxy_pass' '$STAGING_CONF') == \$(grep -c 'proxy_pass http://127.0.0.1:9204;' '$STAGING_CONF') ]]"

# ---------- nginx -t on the assembled configuration ----------
mkdir -p "$WORK/logs" "$WORK/temp"
sed "s#/var/log/nginx/#/work/logs/#g" "$WORK/block.conf" >"$WORK/block.test.conf"
sed "s#/var/log/nginx/#/work/logs/#g" "$STAGING_CONF" >"$WORK/staging.test.conf"
cp "$HERE/finanzas-personal-ratelimit.conf" "$HERE/finanzas-logging.conf" "$STAGING_ZONES" "$WORK/"
cat >"$WORK/nginx.conf" <<NGINX
worker_processes 1;
error_log /work/logs/error.log;
pid /work/logs/nginx.pid;
events { worker_connections 16; }
http {
    include /work/finanzas-personal-ratelimit.conf;
    include /work/finanzas-logging.conf;
    include /work/finanzas-staging-ratelimit.conf;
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
    include /work/staging.test.conf;
}
NGINX

# One deterministic path everywhere (CI and a workstation): the pinned nginx image, run as in the
# VPS layout. Docker is required; the version and digest are bumped on purpose.
readonly NGINX_IMAGE="nginx:1.30.5-alpine@sha256:0985e772fb9f729e6fa0980da05fca5d9c468e870eed43071545afa9d2e27d94"
check "nginx -t accepts the assembled configuration (Docker, pinned image)"   docker run --rm -v "$WORK:/work" "$NGINX_IMAGE" nginx -e /dev/stderr -p /work -c /work/nginx.conf -t

((fail == 0))

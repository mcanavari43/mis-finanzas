#!/usr/bin/env bash
# Smoke check of a running Mis Finanzas instance, from the outside. Read-only:
# only GET requests, no credentials, nothing is created or changed.
#
#   deploy/vps/smoke-check.sh <demo|staging|prod> <base-url>
#
#   deploy/vps/smoke-check.sh demo https://demo.finanzas.omnigestion.app
#   deploy/vps/smoke-check.sh staging https://staging.finanzas.omnigestion.app
#   deploy/vps/smoke-check.sh prod https://finanzas.omnigestion.app
#   deploy/vps/smoke-check.sh prod http://127.0.0.1:9201   # on the VPS, bypassing nginx
#
# What it verifies:
#   both  health is UP; the manifest is public; internal actuator endpoints are
#         not exposed (404, or 302 to the app's own /login); /admin answers 404
#         to an anonymous visitor
#   demo  the dashboard opens with no login (the visitor is signed in as the
#         demo user); the login, registration, reset, settings and contact
#         routes are 404
#   prod  the app's own login page is served (no proxy basic-auth prompt); / is
#         the public landing page (200, with the guided tour); the privacy
#         notice /privacidad and the "Quiero usarla" form /contacto are
#         public; the dashboard
#         sends an anonymous visitor to /login; over https, the landing page
#         carries no noindex X-Robots-Tag
#   staging  the same as prod, except that over https nginx's X-Robots-Tag
#         must be present once and say noindex
#   https (base-url starting with https://) the security headers (sent by the
#         app, plus Permissions-Policy from nginx) are present exactly once,
#         HSTS included, and plain http redirects to https (skipped for http://
#         URLs: nginx is not in the path there and the app sends no HSTS)
#
# Exit code: 0 all checks passed, 1 at least one failed, 2 wrong usage.
set -uo pipefail

usage() {
  echo "usage: ${0##*/} <demo|staging|prod> <base-url>" >&2
  exit 2
}

[[ $# -eq 2 ]] || usage
readonly MODE="$1"
BASE="$2"
[[ "$MODE" == "demo" || "$MODE" == "staging" || "$MODE" == "prod" ]] || usage
[[ "$BASE" =~ ^https?://[A-Za-z0-9.-]+(:[0-9]{1,5})?/?$ ]] || usage
BASE="${BASE%/}"
readonly BASE

pass=0
fail=0

ok() { pass=$((pass + 1)); printf 'ok   %s\n' "$1"; }
bad() { fail=$((fail + 1)); printf 'FAIL %s\n' "$1"; }

# status <path> -> HTTP status code (no redirects followed); 000 when unreachable.
status() {
  curl -sS -o /dev/null -w '%{http_code}' --max-time 15 "$BASE$1" 2>/dev/null || true
}
# headers <path> -> the response headers (no redirects followed).
headers() {
  curl -sS -D - -o /dev/null --max-time 15 "$BASE$1" 2>/dev/null | tr -d '\r' || true
}
# body <path> -> the response body.
body() {
  curl -sS --max-time 15 "$BASE$1" 2>/dev/null || true
}

expect_status() { # expect_status <path> <code> [description]
  local got
  got="$(status "$1")"
  if [[ "$got" == "$2" ]]; then ok "${3:-GET $1 -> $2}"; else bad "${3:-GET $1}: expected $2, got ${got:-none}"; fi
}

# ---------- both modes ----------
if [[ "$(body /actuator/health)" == *'"status":"UP"'* ]]; then ok "health is UP"; else bad "health is not UP"; fi
expect_status /manifest.webmanifest 200 "the manifest is public"
# An anonymous visitor gets 404, or a redirect to the app's own login page (Spring Security sends
# unknown or protected paths there), which is just as safe.
code="$(status /actuator/env)"
got="$(headers /actuator/env | awk 'tolower($1) == "location:" { print $2 }')"
if [[ "$code" == "404" ]] || [[ "$code" == "302" && ("$got" == "$BASE/login" || "$got" == "/login") ]]; then
  ok "internal actuator endpoints are not exposed"
else
  bad "internal actuator endpoints are not exposed: expected 404 or a redirect to $BASE/login, got ${code:-none}${got:+ to $got}"
fi
expect_status /admin 404 "/admin answers 404 to an anonymous visitor"

# ---------- per mode ----------
if [[ "$MODE" == "demo" ]]; then
  expect_status / 200 "the demo dashboard opens without logging in"
  for path in /login /register /reset /settings /contacto; do
    expect_status "$path" 404 "$path is not available in the demo"
  done
  PAGE=/
else
  expect_status /login 200 "the login page is served"
  if [[ "$(body /login)" == *'type="password"'* ]]; then ok "  ... and is the app's own login form"; else bad "  ... but it is not the app's login form"; fi
  # The bare domain is the public landing page; every app page still needs a session.
  expect_status / 200 "the landing page is public"
  if [[ "$(body /)" == *'class="tour-step"'* ]]; then ok "  ... and shows the guided tour"; else bad "  ... but it is not the landing page"; fi
  # Linked from the sign-up form, so it must be readable before signing in.
  expect_status /privacidad 200 "the privacy notice is public"
  if [[ "$(body /privacidad)" == *'Garante per la protezione dei dati personali'* ]]; then ok "  ... and is the privacy notice"; else bad "  ... but it is not the privacy notice"; fi
  # The landing's "Quiero usarla" button leads here, so it must be reachable without an account.
  expect_status /contacto 200 "the contact form is public"
  if [[ "$(body /contacto)" == *'name="wish"'* ]]; then ok "  ... and is the contact form"; else bad "  ... but it is not the contact form"; fi
  got="$(headers /dashboard | awk 'tolower($1) == "location:" { print $2 }')"
  if [[ "$(status /dashboard)" == "302" && "$got" == *"/login" ]]; then ok "the dashboard sends an anonymous visitor to /login"; else bad "the dashboard does not send an anonymous visitor to /login (location: ${got:-none})"; fi
  PAGE=/login
fi

# ---------- https only: what nginx adds ----------
if [[ "$BASE" == https://* ]]; then
  response="$(headers "$PAGE")"
  for header in strict-transport-security x-content-type-options referrer-policy x-frame-options \
    permissions-policy content-security-policy; do
    n="$(printf '%s\n' "$response" | grep -ci "^$header:" || true)"
    if [[ "$n" == "1" ]]; then ok "header $header present once"; else bad "header $header appears $n times (expected 1)"; fi
  done
  if [[ "$MODE" == "prod" ]]; then
    # Search engines may index the landing page: nginx must not add a noindex X-Robots-Tag to prod.
    robots="$(headers / | grep -i '^x-robots-tag:' || true)"
    if [[ "$robots" == *noindex* ]]; then bad "the landing page carries a noindex X-Robots-Tag (${robots}); remove it from the prod vhost"; else ok "the landing page can be indexed (no noindex X-Robots-Tag)"; fi
  fi
  if [[ "$MODE" == "staging" ]]; then
    robots="$(printf '%s
' "$response" | grep -i '^x-robots-tag:' || true)"
    n="$(printf '%s' "$robots" | grep -ci '^x-robots-tag:' || true)"
    if [[ "$n" == "1" ]]; then ok "header x-robots-tag present once"; else bad "header x-robots-tag appears $n times (expected 1)"; fi
    if [[ "$robots" == *noindex* ]]; then ok "  ... and asks search engines not to index staging"; else bad "  ... but does not say noindex (${robots:-none})"; fi
  fi
  if printf '%s\n' "$response" | grep -i '^strict-transport-security:' | grep -qiE 'includeSubDomains|preload'; then
    bad "HSTS must not carry includeSubDomains or preload"
  else
    ok "HSTS carries neither includeSubDomains nor preload"
  fi
  plain="http://${BASE#https://}"
  code="$(curl -sS -o /dev/null -w '%{http_code}' --max-time 15 "$plain/" 2>/dev/null || true)"
  if [[ "$code" == "301" || "$code" == "302" || "$code" == "307" || "$code" == "308" ]]; then ok "plain http redirects to https"; else bad "plain http answered ${code:-none} instead of redirecting"; fi
else
  echo "skip header and http-redirect checks: $BASE is plain http (nginx is not in the path)"
fi

printf '\n%d passed, %d failed\n' "$pass" "$fail"
((fail == 0))

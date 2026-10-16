#!/usr/bin/env bash
# Tests for smoke-check.sh against a stubbed curl: a healthy demo and prod
# pass, and each way an instance can be wrong makes it fail. Nothing is
# contacted. Run from anywhere:
#
#   bash deploy/vps/test-smoke-check.sh
set -euo pipefail

SCRIPT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/smoke-check.sh"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

pass=0
fail=0

# ---------- stub curl ----------
# Serves $STUB_DIR/routes/<sanitised url>.{status,headers,body}; unknown URLs are 404.
mkdir -p "$WORK/bin"
cat >"$WORK/bin/curl" <<'STUB'
#!/usr/bin/env bash
url="${*: -1}"
key="${url//[^A-Za-z0-9]/_}"
dir="$STUB_DIR/routes"
mode=body
for arg in "$@"; do
  [[ "$arg" == "-D" ]] && mode=headers
  [[ "$arg" == "-w" ]] && mode=status
done
case "$mode" in
  status) if [[ -f "$dir/$key.status" ]]; then cat "$dir/$key.status"; else printf 404; fi ;;
  headers) [[ -f "$dir/$key.headers" ]] && cat "$dir/$key.headers" ;;
  body) [[ -f "$dir/$key.body" ]] && cat "$dir/$key.body" ;;
esac
exit 0
STUB
chmod +x "$WORK/bin/curl"

# ---------- helpers ----------
new_case() {
  CASE="$WORK/case$((pass + fail))"
  mkdir -p "$CASE/routes"
}

# route <url> <status> [body] [headers...]
route() {
  local url="$1" status="$2" body="${3:-}"
  local key="${url//[^A-Za-z0-9]/_}"
  shift 3 || shift $#
  printf '%s' "$status" >"$CASE/routes/$key.status"
  printf '%s' "$body" >"$CASE/routes/$key.body"
  { printf 'HTTP/2 %s\r\n' "$status"; for h in "$@"; do printf '%s\r\n' "$h"; done; } >"$CASE/routes/$key.headers"
}

SECURITY_HEADERS=(
  "strict-transport-security: max-age=31536000"
  "x-content-type-options: nosniff"
  "referrer-policy: same-origin"
  "x-frame-options: DENY"
  "permissions-policy: camera=()"
  "content-security-policy: default-src 'self'"
)

# healthy_common <base>
healthy_common() {
  route "$1/actuator/health" 200 '{"status":"UP"}'
  route "$1/manifest.webmanifest" 200 '{}'
}

healthy_demo() { # healthy_demo <base> [extra headers...]
  local base="$1"; shift
  healthy_common "$base"
  route "$base/" 200 '<html>demo</html>' "${SECURITY_HEADERS[@]}" "$@"
}

healthy_prod() { # healthy_prod <base>
  local base="$1"
  healthy_common "$base"
  route "$base/login" 200 '<input type="password" name="password">' "${SECURITY_HEADERS[@]}"
  route "$base/" 200 '<li class="tour-step" id="step-1">' "${SECURITY_HEADERS[@]}"
  route "$base/privacidad" 200 '<p>Garante per la protezione dei dati personali</p>'
  route "$base/contacto" 200 '<textarea id="wish" name="wish"></textarea>'
  route "$base/dashboard" 302 '' "location: $base/login"
}

healthy_staging() { # healthy_staging <base>: prod plus the noindex header from nginx
  local base="$1"
  healthy_common "$base"
  route "$base/login" 200 '<input type="password" name="password">' "${SECURITY_HEADERS[@]}" "x-robots-tag: noindex, nofollow"
  route "$base/" 200 '<li class="tour-step" id="step-1">' "${SECURITY_HEADERS[@]}" "x-robots-tag: noindex, nofollow"
  route "$base/privacidad" 200 '<p>Garante per la protezione dei dati personali</p>'
  route "$base/contacto" 200 '<textarea id="wish" name="wish"></textarea>'
  route "$base/dashboard" 302 '' "location: $base/login"
}

http_redirect() { route "http://${1#https://}/" 301 ''; }

run_smoke() { # run_smoke <mode> <url> -> sets RC and OUT
  set +e
  OUT="$(env PATH="$WORK/bin:$PATH" STUB_DIR="$CASE" bash "$SCRIPT" "$@" 2>&1)"
  RC=$?
  set -e
}

check() { # check <description> <condition...>
  local desc="$1"; shift
  if "$@"; then
    pass=$((pass + 1)); printf 'ok   %s\n' "$desc"
  else
    fail=$((fail + 1)); printf 'FAIL %s\n' "$desc"; printf '%s\n' "$OUT" | sed 's/^/     | /'
  fi
}
rc_is() { [[ "$RC" == "$1" ]]; }
reports() { [[ "$OUT" == *"$1"* ]]; }

DEMO=https://demo.example.org
PROD=https://finanzas.example.org
STAGING=https://staging.example.org

# ---------- healthy instances pass ----------
new_case; healthy_demo "$DEMO"; http_redirect "$DEMO"
run_smoke demo "$DEMO"
check "a healthy demo passes" rc_is 0
check "  ... and reports no failure" bash -c "[[ '$OUT' != *FAIL* ]]"

new_case; healthy_prod "$PROD"; http_redirect "$PROD"
run_smoke prod "$PROD/"
check "a healthy prod passes (trailing slash accepted)" rc_is 0

new_case; healthy_prod http://127.0.0.1:9201
run_smoke prod http://127.0.0.1:9201
check "a healthy prod on plain http (loopback) passes without the nginx checks" rc_is 0
check "  ... and says it skipped them" reports "skip header and http-redirect checks"

new_case; healthy_staging "$STAGING"; http_redirect "$STAGING"
run_smoke staging "$STAGING"
check "a healthy staging passes" rc_is 0
check "  ... and checks the noindex header" reports "header x-robots-tag present once"

new_case; healthy_staging http://127.0.0.1:9204
run_smoke staging http://127.0.0.1:9204
check "a healthy staging on plain http (loopback) passes without the nginx checks" rc_is 0

# ---------- every wrong state fails ----------
new_case; healthy_prod "$PROD"; http_redirect "$PROD"; route "$PROD/actuator/health" 200 '{"status":"DOWN"}'
run_smoke prod "$PROD"
check "a DOWN health check fails" rc_is 1

new_case; healthy_prod "$PROD"; http_redirect "$PROD"; route "$PROD/login" 401 ''
run_smoke prod "$PROD"
check "prod answering 401 on /login (leftover basic auth) fails" rc_is 1

new_case; healthy_prod "$PROD"; http_redirect "$PROD"; route "$PROD/login" 200 '<html>no form</html>' "${SECURITY_HEADERS[@]}"
run_smoke prod "$PROD"
check "prod serving something that is not the login form fails" rc_is 1

new_case; healthy_prod "$PROD"; http_redirect "$PROD"; route "$PROD/dashboard" 200 '<html>dashboard</html>'
run_smoke prod "$PROD"
check "prod opening the dashboard without logging in fails" rc_is 1

new_case; healthy_prod "$PROD"; http_redirect "$PROD"; route "$PROD/" 302 '' "location: $PROD/login"
run_smoke prod "$PROD"
check "prod sending an anonymous visitor of / to /login (no landing page) fails" rc_is 1

new_case; healthy_prod "$PROD"; http_redirect "$PROD"; route "$PROD/" 200 '<html>something else</html>'
run_smoke prod "$PROD"
check "prod serving something that is not the landing page at / fails" rc_is 1

new_case; healthy_prod "$PROD"; http_redirect "$PROD"; route "$PROD/privacidad" 302 '' "location: $PROD/login"
run_smoke prod "$PROD"
check "prod sending an anonymous visitor of /privacidad to /login fails" rc_is 1
check "  ... and names the privacy notice" reports "FAIL the privacy notice is public"

new_case; healthy_prod "$PROD"; http_redirect "$PROD"; route "$PROD/privacidad" 200 '<html>something else</html>'
run_smoke prod "$PROD"
check "prod serving something that is not the privacy notice fails" rc_is 1

new_case; healthy_staging "$STAGING"; http_redirect "$STAGING"; route "$STAGING/privacidad" 404 ''
run_smoke staging "$STAGING"
check "staging without the privacy notice fails" rc_is 1

new_case; healthy_prod "$PROD"; http_redirect "$PROD"; route "$PROD/contacto" 302 '' "location: $PROD/login"
run_smoke prod "$PROD"
check "prod sending an anonymous visitor of /contacto to /login fails" rc_is 1
check "  ... and names the contact form" reports "FAIL the contact form is public"

new_case; healthy_prod "$PROD"; http_redirect "$PROD"; route "$PROD/contacto" 200 '<html>something else</html>'
run_smoke prod "$PROD"
check "prod serving something that is not the contact form fails" rc_is 1

new_case; healthy_staging "$STAGING"; http_redirect "$STAGING"; route "$STAGING/contacto" 404 ''
run_smoke staging "$STAGING"
check "staging without the contact form fails" rc_is 1

new_case; healthy_prod "$PROD"; http_redirect "$PROD"
route "$PROD/" 200 '<li class="tour-step">' "${SECURITY_HEADERS[@]}" "x-robots-tag: noindex, nofollow"
run_smoke prod "$PROD"
check "prod hiding the landing page from search engines (noindex) fails" rc_is 1
check "  ... and says to remove it from the vhost" reports "remove it from the prod vhost"

new_case; healthy_prod "$PROD"; http_redirect "$PROD"
run_smoke prod "$PROD"
check "a healthy prod reports the landing page as indexable" reports "ok   the landing page can be indexed"

new_case; healthy_prod "$PROD"; http_redirect "$PROD"; route "$PROD/admin" 200 'admin'
run_smoke prod "$PROD"
check "an anonymous visitor reaching /admin fails" rc_is 1

new_case; healthy_prod "$PROD"; http_redirect "$PROD"; route "$PROD/actuator/env" 200 '{}'
run_smoke prod "$PROD"
check "an exposed actuator endpoint fails" rc_is 1

new_case; healthy_prod "$PROD"; http_redirect "$PROD"
run_smoke prod "$PROD"
check "an actuator endpoint answering 404 passes" reports "ok   internal actuator endpoints are not exposed"

new_case; healthy_prod "$PROD"; http_redirect "$PROD"; route "$PROD/actuator/env" 302 '' "location: $PROD/login"
run_smoke prod "$PROD"
check "an actuator endpoint redirecting an anonymous visitor to the app's /login passes" rc_is 0

new_case; healthy_prod "$PROD"; http_redirect "$PROD"; route "$PROD/actuator/env" 302 '' "location: /login"
run_smoke prod "$PROD"
check "  ... also with a relative Location" rc_is 0

new_case; healthy_prod "$PROD"; http_redirect "$PROD"
route "$PROD/actuator/env" 302 '' "location: https://elsewhere.example.org/login"
run_smoke prod "$PROD"
check "an actuator endpoint redirecting anywhere else fails" rc_is 1

new_case; healthy_prod "$PROD"; http_redirect "$PROD"
route "$PROD/login" 200 '<input type="password">' "${SECURITY_HEADERS[@]:1}"
run_smoke prod "$PROD"
check "a missing HSTS header fails" rc_is 1

new_case; healthy_prod "$PROD"; http_redirect "$PROD"
route "$PROD/login" 200 '<input type="password">' "${SECURITY_HEADERS[@]}" "x-frame-options: DENY"
run_smoke prod "$PROD"
check "a duplicated header fails" rc_is 1

new_case; healthy_prod "$PROD"; http_redirect "$PROD"
route "$PROD/login" 200 '<input type="password">' "${SECURITY_HEADERS[@]:1}" "strict-transport-security: max-age=31536000; includeSubDomains"
run_smoke prod "$PROD"
check "HSTS with includeSubDomains fails" rc_is 1

new_case; healthy_prod "$PROD"
run_smoke prod "$PROD"
check "plain http that does not redirect fails" rc_is 1

new_case; healthy_demo "$DEMO"; http_redirect "$DEMO"; route "$DEMO/" 302 '' "location: $DEMO/login"
run_smoke demo "$DEMO"
check "a demo that asks for a login fails" rc_is 1

new_case; healthy_demo "$DEMO"; http_redirect "$DEMO"; route "$DEMO/login" 200 '<form>'
run_smoke demo "$DEMO"
check "a demo that serves the login page fails" rc_is 1

new_case; healthy_demo "$DEMO"; http_redirect "$DEMO"; route "$DEMO/settings" 200 '<form>'
run_smoke demo "$DEMO"
check "a demo that serves settings fails" rc_is 1

new_case; healthy_demo "$DEMO"; http_redirect "$DEMO"; route "$DEMO/contacto" 200 '<form>'
run_smoke demo "$DEMO"
check "a demo that serves the contact form fails" rc_is 1

new_case; healthy_prod "$STAGING"; http_redirect "$STAGING"
run_smoke staging "$STAGING"
check "staging without the noindex header fails" rc_is 1

new_case; healthy_staging "$STAGING"; http_redirect "$STAGING"
route "$STAGING/login" 200 '<input type="password">' "${SECURITY_HEADERS[@]}" "x-robots-tag: all"
run_smoke staging "$STAGING"
check "staging with an x-robots-tag that allows indexing fails" rc_is 1

new_case; healthy_staging "$STAGING"; http_redirect "$STAGING"; route "$STAGING/dashboard" 200 '<html>dashboard</html>'
run_smoke staging "$STAGING"
check "staging opening the dashboard without logging in fails" rc_is 1

new_case; healthy_staging "$STAGING"; http_redirect "$STAGING"; route "$STAGING/login" 401 ''
run_smoke staging "$STAGING"
check "staging behind a proxy password prompt fails" rc_is 1

# ---------- usage ----------
for args in "" "demo" "stage https://x.example.org" "demo not-a-url" "demo ftp://x.example.org" \
  "demo https://x.example.org/path" "demo https://x.example.org extra"; do
  new_case
  # shellcheck disable=SC2086  # the words are split on purpose
  run_smoke $args
  check "rejects the arguments '$args' with exit 2" rc_is 2
done

printf '\n%d passed, %d failed\n' "$pass" "$fail"
((fail == 0))

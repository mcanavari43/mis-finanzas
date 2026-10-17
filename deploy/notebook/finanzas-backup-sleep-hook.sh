#!/usr/bin/env bash
# systemd-sleep hook: records WHEN the machine last resumed, so that
# finanzas-backup-suspend can tell a timer wake-up from the owner opening the lid.
#
# Installed root-owned (mode 755) as /usr/lib/systemd/system-sleep/finanzas-backup.
# systemd-sleep calls every hook there as root with: $1 = pre|post, $2 = the action.
# The stamp lives in /run (tmpfs, root-writable only), so it also disappears at boot.
set -euo pipefail
umask 022

readonly STAMP="${FINANZAS_SUSPEND_RESUME_STAMP:-/run/finanzas-backup-resume}"

if [[ "${1:-}" == "post" ]]; then
  date +%s >"$STAMP.tmp"
  mv -f -- "$STAMP.tmp" "$STAMP"
fi

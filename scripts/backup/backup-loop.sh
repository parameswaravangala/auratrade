#!/bin/sh
# Nightly pg_dump for the always-on stack (docker-compose.yml, service "backup").
# Checks every 10 minutes; once local time (TZ) is at or after BACKUP_AFTER (HHMM) and today's dump
# is missing, writes /backups/auratrade-YYYY-MM-DD.dump (custom format), then keeps the newest
# BACKUP_KEEP dumps. A dump is written to a .tmp file first, so a failed run never leaves a
# truncated file under the final name.
# The 1-minute candle partitions (candle_m1_*, ADR 0078) and live candle quality flags are dumped as
# schema only: hundreds of GB that the intraday backfill can download again. Restoring a dump
# therefore leaves 1-minute history empty; see docs/runbooks/always-on.md.
set -u
AFTER="${BACKUP_AFTER:-2130}"
KEEP="${BACKUP_KEEP:-14}"
mkdir -p /backups
echo "backup: dumps after ${AFTER} local time, keeping ${KEEP}"
while true; do
  today=$(date +%F)
  now=$(date +%H%M)
  target="/backups/auratrade-${today}.dump"
  if [ ! -f "$target" ] && [ "$now" -ge "$AFTER" ]; then
    if pg_dump --format=custom --exclude-table-data='candle_m1_*' \
        --exclude-table-data=candle_quality --file="${target}.tmp"; then
      mv "${target}.tmp" "$target"
      echo "backup: wrote ${target} ($(du -h "$target" | cut -f1))"
      ls -1t /backups/auratrade-*.dump | tail -n +"$((KEEP + 1))" | xargs -r rm -f
    else
      rm -f "${target}.tmp"
      echo "backup: FAILED for ${today}; retrying in 10 minutes" >&2
    fi
  fi
  sleep 600
done

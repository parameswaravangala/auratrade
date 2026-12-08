#!/usr/bin/env bash
# Probe dated NSE capital-market bhavcopy paths. A missing report is only a candidate closure:
# confirm archive completeness and reconcile against annual circulars and actual NIFTY sessions.
# Usage: bash scripts/calendar/probe-nse-trading-days.sh 2017-01-01 2017-12-31 days.csv
set -euo pipefail
export LC_ALL=C TZ=Asia/Kolkata
if [ "$#" -ne 3 ]; then
  echo "Usage: $0 FROM TO OUTPUT" >&2
  exit 2
fi
d=$(date -d "$1" +%F); end=$(date -d "$2" +%F); out="$3"
if [[ "$d" > "$end" || "$end" > "$(date -d yesterday +%F)" ]]; then
  echo "Choose an ordered range of completed dates; never probe future sessions." >&2
  exit 2
fi
: > "$out"
while [[ "$d" < "$end" || "$d" == "$end" ]]; do
  ymd=$(date -d "$d" +%Y%m%d)
  if [[ "$d" < "2024-01-01" ]]; then
    year=$(date -d "$d" +%Y)
    mon=$(date -d "$d" +%b | tr '[:lower:]' '[:upper:]')
    day=$(date -d "$d" +%d)
    url="https://nsearchives.nseindia.com/content/historical/EQUITIES/$year/$mon/cm$day$mon${year}bhav.csv.zip"
  else
    url="https://nsearchives.nseindia.com/content/cm/BhavCopy_NSE_CM_0_0_0_${ymd}_F_0000.csv.zip"
  fi
  code=$(curl --silent --show-error --output /dev/null --head --max-time 20 \
    --user-agent "Mozilla/5.0" --write-out '%{http_code}' "$url") || code=000
  printf '%s,%s,%s\n' "$d" "$(date -d "$d" +%a)" "$code" >> "$out"
  sleep 0.25
  d=$(date -d "$d + 1 day" +%F)
done

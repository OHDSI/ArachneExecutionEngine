#!/usr/bin/env bash
set -e

JAIL=$1
ANALYSIS_ENTRY_FILE=$2

WORKER=$4
SESSION=$(schroot -b -c ee-r-env </dev/null)
analysis_status=0
schroot -r -c "$SESSION" -u root --directory="/$JAIL" -- /usr/bin/env -i \
 PATH="$PATH" HOME=/root /bin/bash -ec "$WORKER" bash "$ANALYSIS_ENTRY_FILE" || analysis_status=$?

cleanup_status=0
schroot -e -c "$SESSION" || cleanup_status=$?
if [ "$analysis_status" -ne 0 ]; then
    exit "$analysis_status"
fi
exit "$cleanup_status"

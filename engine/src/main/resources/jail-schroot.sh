#!/usr/bin/env bash
set -eu

job=$1
entry=$2
worker=$4

user=$(id -un)
if (( EUID == 0 )); then
    user=nobody
    find "$job" -xdev \( -type d -o \( -type f -links 1 \) \) -exec chown -h "$user" -- {} +
fi

session=$(schroot -b -c ee-r-env </dev/null)
analysis_status=0
schroot -r -c "$session" -u "$user" --directory="$job" -- /usr/bin/env -i \
    PATH="$PATH" setpriv --no-new-privs /bin/bash -ec "$worker" bash "./$entry" || analysis_status=$?

cleanup_status=0
schroot -e -c "$session" || cleanup_status=$?
if (( analysis_status != 0 )); then
    exit "$analysis_status"
fi
exit "$cleanup_status"

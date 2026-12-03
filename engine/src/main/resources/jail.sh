#!/usr/bin/env bash
set -e

JAIL=$1
ANALYSIS_FILE=$2
DIST_ARCHIVE=$3

sudo tar xzf "$DIST_ARCHIVE" -C "$JAIL"
export R_HOME=/usr/lib/R
sudo cp /etc/resolv.conf "$JAIL/etc/resolv.conf"

if [[ -n "$BQ_KEYFILE" ]]; then
    sudo mkdir -p "$(dirname "$JAIL/$BQ_KEYFILE")"
    sudo cp "$BQ_KEYFILE" "$JAIL/$BQ_KEYFILE"
fi

# Pass the analysis environment through stdin so credentials stay out of process arguments and files.
analysis_environment() {
    local name
    for name in DATA_SOURCE_NAME DBMS_USERNAME DBMS_PASSWORD DBMS_TYPE CONNECTION_STRING \
            DBMS_SCHEMA TARGET_SCHEMA RESULT_SCHEMA COHORT_TARGET_TABLE ANALYSIS_ID PATH HOME JDBC_DRIVER_PATH; do
        printf '%s=%s\0' "$name" "${!name}"
    done
}

# The launcher reaps the environment writer while sudo supervises the jail.
analysis_environment | sudo unshare --fork --pid --kill-child -- chroot "$JAIL" /bin/bash -ec '
    mount -t proc proc /proc
    while IFS= read -r -d "" entry; do
        export "$entry"
    done
    # Keep the shell as namespace init so the overseer can signal R as an ordinary child.
    Rscript "/$1"
    exit $?
' bash "$ANALYSIS_FILE"

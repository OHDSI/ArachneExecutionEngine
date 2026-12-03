#!/usr/bin/env bash
set -e

JAIL=$1
ANALYSIS_FILE=$2
DIST_ARCHIVE=$3
WORKER=$4

sudo tar xzf "$DIST_ARCHIVE" -C "$JAIL" </dev/null
sudo cp /etc/resolv.conf "$JAIL/etc/resolv.conf" </dev/null

# Keep the shell as namespace init so the overseer can signal R as an ordinary child.
sudo unshare --fork --pid --kill-child -- chroot "$JAIL" /usr/bin/env -i PATH="$PATH" HOME=/root /bin/bash -ec '
    mount -t proc proc /proc
    /bin/bash -ec "$2" bash "$1"
    exit $?
' bash "/$ANALYSIS_FILE" "$WORKER"

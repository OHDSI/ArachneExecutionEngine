#!/usr/bin/env bash
set -eu

job=$1
entry=$2
archive=$3
worker=$4
stage="$job.runtime"
root="$stage/root"

# The parent stays private even if tar restores permissions on the root directory.
sudo mkdir -m 700 -- "$stage"
sudo mkdir -- "$root"
sudo tar xzf "$archive" -C "$root" </dev/null
sudo cp --remove-destination /etc/resolv.conf "$root/etc/resolv.conf" </dev/null
sudo mkdir -p -- "$root/work" "$root/proc"

uid=$(id -u)
gid=$(id -g)
if (( uid == 0 )); then
    uid=65534
    gid=65534
    # The input directory is private and can contain owner-only credential files.
    find "$job" -xdev \( -type d -o \( -type f -links 1 \) \) -exec chown -h "$uid:$gid" -- {} +
elif (( gid == 0 )); then
    gid=65534
fi

# All mounts disappear when the namespace exits, including on cancellation.
sudo unshare --mount --propagation private --fork --pid --kill-child -- /bin/bash -ec '
    root=$1
    mount --bind "$2" "$root/work"
    mount -o remount,bind,nosuid,nodev "$root/work"
    mount -t proc -o nosuid,nodev,noexec proc "$root/proc"
    exec setpriv --no-new-privs chroot --userspec="+$3:+$4" --groups="+$4" "$root" \
        /usr/bin/env -i PATH="$PATH" /bin/bash -ec "$6" bash "$5" /work
' bash "$root" "$job" "$uid" "$gid" "./$entry" "$worker"

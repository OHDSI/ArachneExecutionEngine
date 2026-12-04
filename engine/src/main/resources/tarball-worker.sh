# The launcher runs this bootstrap inside the selected R environment.
if (( EUID == 0 )) || [[ $(id -g) == 0 ]]; then
    echo "Tarball R requires a non-root worker UID and GID" >&2
    exit 1
fi
cd -- "${2:-.}"
HOME=$(mktemp -d /tmp/ee-r-home.XXXXXXXX)
export HOME
trap 'rm -rf -- "$HOME"' EXIT

while IFS= read -r -d '' entry; do
    if [[ -z "$entry" ]]; then
        if [[ -n ${BQ_KEYFILE:-} ]]; then
            # The credential provider has already staged the key in the job directory.
            key="$PWD/${BQ_KEYFILE##*/}"
            export CONNECTION_STRING="${CONNECTION_STRING//"$BQ_KEYFILE"/"$key"}"
            export BQ_KEYFILE="$key"
        fi
        Rscript "$1"
        exit $?
    fi
    export "$entry"
done
echo "Incomplete tarball worker environment" >&2
exit 1

# The launcher runs this bootstrap inside the selected R environment.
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

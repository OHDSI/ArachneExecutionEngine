#!/usr/bin/env bash
set -e

JAIL=$1
ANALYSIS_ENTRY_FILE=$2

SESSION=$(schroot -b -p -c ee-r-env)
analysis_status=0
schroot -r -c "$SESSION" -u root --directory="/$JAIL" -- /usr/bin/env -i \
 DATA_SOURCE_NAME="$DATA_SOURCE_NAME" DBMS_USERNAME="$DBMS_USERNAME" \
 DBMS_PASSWORD="$DBMS_PASSWORD" DBMS_TYPE="$DBMS_TYPE" \
 CONNECTION_STRING="$CONNECTION_STRING" DBMS_SCHEMA="$DBMS_SCHEMA" \
 TARGET_SCHEMA="$TARGET_SCHEMA" RESULT_SCHEMA="$RESULT_SCHEMA" \
 COHORT_TARGET_TABLE="$COHORT_TARGET_TABLE" ANALYSIS_ID="$ANALYSIS_ID" PATH="$PATH" \
 HOME="$HOME" IMPALA_DRIVER_PATH="$IMPALA_DRIVER_PATH" \
 Rscript "$ANALYSIS_ENTRY_FILE" || analysis_status=$?

cleanup_status=0
schroot -e -c "$SESSION" || cleanup_status=$?
if [ "$analysis_status" -ne 0 ]; then
    exit "$analysis_status"
fi
exit "$cleanup_status"

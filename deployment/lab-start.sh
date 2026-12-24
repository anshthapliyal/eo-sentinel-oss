#!/usr/bin/env bash
# Starts the backend on Coditas Lab (see lab.yml). The lab provides
# DATABASE_URL=postgres://user:password@host:port/db, which JDBC cannot read, so split it into the
# DB_URL, DB_USERNAME and DB_PASSWORD values that application.yml expects.
set -euo pipefail

: "${DATABASE_URL:?DATABASE_URL is not set}"

# Undo percent-encoding in the user name and password.
decode() { printf '%b' "${1//%/\\x}"; }

rest="${DATABASE_URL#*://}"
credentials="${rest%@*}"
DB_URL="jdbc:postgresql://${rest##*@}"
DB_USERNAME="$(decode "${credentials%%:*}")"
DB_PASSWORD="$(decode "${credentials#*:}")"
export DB_URL DB_USERNAME DB_PASSWORD

cd "$(dirname "$0")/.."
exec java -XX:MaxRAMPercentage=70 -XX:+ExitOnOutOfMemoryError \
  -jar backend/build/libs/sentinel-backend-0.0.1-SNAPSHOT.jar

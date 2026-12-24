#!/bin/sh
set -eu

# Build JDBC URL from Render's Postgres properties when DATABASE_URL isn't already jdbc:
case "${DATABASE_URL:-}" in
  jdbc:*)
    export DATABASE_URL
    ;;
  postgres://*|postgresql://*)
    # Strip scheme and parse optional user:pass@host[:port]/db[?query]
    rest="${DATABASE_URL#*://}"
    authority="${rest%%/*}"
    path_and_query="${rest#*/}"
    case "$authority" in
      *@*)
        creds="${authority%@*}"
        hostport="${authority##*@}"
        if [ -z "${DATABASE_USERNAME:-}" ]; then
          export DATABASE_USERNAME="${creds%%:*}"
        fi
        case "$creds" in
          *:*)
            if [ -z "${DATABASE_PASSWORD:-}" ]; then
              export DATABASE_PASSWORD="${creds#*:}"
            fi
            ;;
        esac
        ;;
      *)
        hostport="$authority"
        ;;
    esac
    case "$hostport" in
      *:*) ;;
      *) hostport="${hostport}:5432" ;;
    esac
    export DATABASE_URL="jdbc:postgresql://${hostport}/${path_and_query}"
    ;;
  "")
    if [ -n "${DATABASE_HOST:-}" ]; then
      export DATABASE_URL="jdbc:postgresql://${DATABASE_HOST}:${DATABASE_PORT:-5432}/${DATABASE_NAME:-tomato_live}"
    fi
    ;;
esac

# Allow REDIS_URL (redis:// or rediss://) to override host/port/password if provided
EXTRA_ARGS=""
if [ -n "${REDIS_URL:-}" ]; then
  EXTRA_ARGS="--spring.data.redis.url=${REDIS_URL}"
fi

# Render injects PORT; fall back to SERVER_PORT or 8080
APP_PORT="${PORT:-${SERVER_PORT:-8080}}"

# shellcheck disable=SC2086
exec java -jar /app/app.jar --server.port="${APP_PORT}" ${EXTRA_ARGS}

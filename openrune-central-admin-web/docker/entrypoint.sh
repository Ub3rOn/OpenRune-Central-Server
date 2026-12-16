#!/bin/sh
set -e
BRIDGE_HOST=127.0.0.1 PORT=18765 node /app/scripts/pg-bridge.mjs &
exec nginx -g 'daemon off;'

#!/usr/bin/env bash
# Kept for compatibility: the databases only. See tools/test-infra.sh for brokers too.
exec "$(dirname "$0")/test-infra.sh" "${1:-up}" db

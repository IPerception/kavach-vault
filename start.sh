#!/usr/bin/env bash
# Kavach opens your browser itself, and a second launch just reopens it.
# Run from anywhere; the jar sits next to this script.
exec java -jar "$(dirname "$0")/kavach.jar" "$@"

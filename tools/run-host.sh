#!/usr/bin/env bash
# Start the simulator: the camera's real server code, on this machine.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
JAVA_HOME=${JAVA_HOME:-$HOME/toolchains/jdk17}
cd "$ROOT"

if [ ! -d out/host/classes ]; then
  tools/build-host.sh
fi

exec "$JAVA_HOME/bin/java" -cp out/host/classes phototransfer.host.HostMain "$@"

#!/usr/bin/env bash
set -euo pipefail

# Use the same Docker Desktop engine when its Linux socket is unavailable.
# The Windows client needs a Windows path for the read-only /tooling bind mount.
root=$PWD
client=docker
python=python3
if [[ -n ${WSL_DISTRO_NAME:-} && ! -S /var/run/docker.sock && -z ${DOCKER_HOST:-}${DOCKER_CONTEXT:-} ]]; then
  client=docker.exe
  python=python.exe
  temp=$(wslpath "$(powershell.exe -NoProfile -Command '[IO.Path]::GetTempPath()' | tr -d '\r')")
  tooling=$(mktemp -d "$temp/ermao-check.XXXXXXXX")
  trap 'rm -rf -- "$tooling"' EXIT
  git archive HEAD scripts | tar -xf - -C "$tooling"
  cd "$tooling"
fi

# Stream only tracked content, preserving executable bits across Windows and Linux.
git -C "$root" archive HEAD |
  "$client" buildx build --platform linux/amd64 --load --target runner \
    -f apps/web/Dockerfile.prod --iidfile startup-image -
image=$(tr -d '\r\n' < startup-image)
# Each invocation owns a unique container, volumes and diagnostic filenames.
started=$SECONDS
"$python" scripts/smoke-container-runtime.py --image "$image" --fault-boundaries &
fault_pid=$!
status=0
"$python" scripts/smoke-container-runtime.py --image "$image" --update-boundaries || status=$?
wait "$fault_pid" || status=$?
echo "Container tests: $((SECONDS - started))s"
exit "$status"

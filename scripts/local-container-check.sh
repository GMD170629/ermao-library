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

if [[ ${1:-} == --image ]]; then
  image=${2:?missing image ID}
else
  # Stream only tracked content, preserving executable bits across platforms.
  git -C "$root" archive HEAD |
    "$client" buildx build --platform linux/amd64 --load --target runner \
      -f apps/web/Dockerfile.prod --iidfile startup-image - >&2
  image=$(tr -d '\r\n' < startup-image)
  if [[ ${1:-} == --build ]]; then
    printf '%s\n' "$image"
    exit 0
  fi
fi
# Each invocation owns a unique container, volumes and diagnostic filenames.
started=$SECONDS
"$python" scripts/smoke-container-runtime.py --image "$image" --fault-boundaries-only &
fault_pid=$!
"$python" scripts/smoke-container-runtime.py --image "$image" &
startup_pid=$!
status=0
"$python" scripts/smoke-container-runtime.py --image "$image" --update-boundaries || status=$?
wait "$fault_pid" || status=$?
wait "$startup_pid" || status=$?
echo "Container tests: $((SECONDS - started))s"
exit "$status"

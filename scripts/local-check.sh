#!/usr/bin/env bash
set -euo pipefail

# Read the index from the Git process that invoked us (including git commit <paths>).
if [[ ${1:-} != --snapshot ]]; then
  case ${1:-staged} in
    staged|full-android) set -- "${1:-staged}" "$(git write-tree)" ;;
    android-beta) set -- android-beta "$(git rev-parse HEAD)" ;;
    v*.*.*) set -- "$1" "$(git rev-parse --verify "${2:-refs/tags/$1}^{commit}")" ;;
    *) echo "Usage: local-check.sh [staged|vX.Y.Z|android-beta|full-android]" >&2; exit 2 ;;
  esac
  # Git exports these for hooks. They must not point into the caller during checkout.
  for variable in $(git rev-parse --local-env-vars); do unset "$variable"; done
  if [[ $OSTYPE == msys* ]]; then
    export WSLENV="${WSLENV:+$WSLENV:}LOCAL_CHECK_BASE:BETA_BUILD_NUMBER:RUN_FULL_ANDROID_REGRESSION:BUILD_ANDROID_INPUT"
    exec wsl.exe --exec bash -l scripts/local-check.sh --snapshot "$@"
  fi
  set -- --snapshot "$@"
fi
shift

# Shared objects, private HEAD/index and build outputs. Never stash or reset the caller.
snapshot=$(mktemp -d)
trap 'rm -rf -- "$snapshot"' EXIT
git clone --quiet --shared --no-checkout . "$snapshot"
git -C "$snapshot" config lfs.storage "$(git rev-parse --path-format=absolute --git-common-dir)/lfs"
if [[ $1 == v*.*.* ]]; then
  git -C "$snapshot" remote set-url origin "$(git remote get-url origin)"
fi
revision=$2
if [[ $1 == staged || $1 == full-android ]]; then
  parents=()
  if git rev-parse --verify -q HEAD >/dev/null; then parents=(-p "$(git rev-parse HEAD)"); fi
  revision=$(git -C "$snapshot" -c user.name=Checks -c user.email=checks@localhost commit-tree "$2" "${parents[@]}" -m staged)
fi
cd "$snapshot"
GIT_LFS_SKIP_SMUDGE=1 git checkout --quiet --detach "$revision"
node_bin="${NVM_DIR:-$HOME/.nvm}/versions/node/v$(cat .nvmrc)/bin"
export PATH="$node_bin:$HOME/.local/bin:$PATH"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export PATH="$PATH:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmake/3.30.5/bin"
node --version
pnpm --version
bash scripts/local-quality.sh "$1"

#!/usr/bin/env bash
# Run inside the isolated checkout created by local-check.sh.
set -euo pipefail
export CI=true GITHUB_EVENT_NAME=push
GITHUB_SHA=$(git rev-parse HEAD)
export GITHUB_SHA
export GITHUB_REF_TYPE=branch GITHUB_REF_NAME="$1"
if [[ $1 == v*.*.* ]]; then
  export GITHUB_REF_TYPE=tag
fi

mobile=false
while IFS= read -r -d '' path; do
  case "$path" in
    apps/mobile/*|\
    packages/reader-contracts/*|\
    packages/reader-core/*|\
    packages/design-contracts/*|\
    apps/web/generated/visual-tokens.*|\
    docs/mobile-reader-architecture.md|\
    AGENTS.md|\
    .cursor/rules/architecture.mdc|\
    apps/api-python/app/api/router.py|\
    apps/api-python/app/bootstrap/auth.py|\
    apps/api-python/app/contracts/http.py|\
    apps/api-python/app/contracts/http_errors.py|\
    apps/api-python/app/core/auth.py|\
    apps/api-python/app/core/authorization.py|\
    apps/api-python/app/db/seed.py|\
    apps/api-python/app/models/auth.py|\
    apps/api-python/app/modules/auth/*|\
    apps/api-python/app/modules/mobile/*|\
    apps/api-python/tests/contract/api/test_mobile_auth_contract.py|\
    apps/api-python/tests/contract/api/test_mobile_compatibility.py|\
    apps/api-python/tests/integration/modules/mobile/*|\
    apps/api-python/tests/test_route_coverage.py|\
    apps/api-python/tests/test_sqlite_database.py|\
    docs/architecture-decisions.md|\
    docs/testing/test-execution-policy.md|\
    .github/workflows/mobile.yml|\
    scripts/*android-beta*|\
    scripts/sign-android-apk.sh|\
    apps/web/public/brand/ermao-library-app-icon-v1.png|\
    apps/web/public/fonts/reader/android-legacy/*) mobile=true ;;
  esac
done < <(git diff-tree --root --no-renames --no-commit-id --name-only -r -z HEAD)
[[ $GITHUB_REF_TYPE == tag || $1 == android-beta ]] && mobile=true

command -v uv
uv --version | grep -E '^uv 0\.11\.29( |$)'
mode_file=$(git rev-parse --git-path build-mode)
GITHUB_OUTPUT="$mode_file" node scripts/release-mode.mjs --published-base
RELEASE_MODE=$(sed -n 's/^release_mode=//p' "$mode_file")
export RELEASE_MODE
args=()
if [[ $GITHUB_REF_TYPE == tag ]]; then
  args+=(--tag "$1")
  GITHUB_REPOSITORY=GMD170629/ermao-library node scripts/validate-release-source.mjs
  if [[ -n ${BUILD_ANDROID_INPUT:-} ]]; then export GITHUB_EVENT_NAME=workflow_dispatch; fi
  GITHUB_OUTPUT="$mode_file" node scripts/release-request.mjs --workflow
elif [[ -n ${LOCAL_CHECK_BASE:-} ]]; then
  args+=(--base-ref "$LOCAL_CHECK_BASE")
fi
node scripts/validate-release-notes.mjs "${args[@]}"
started=$SECONDS
node --test scripts/release-request.test.mjs scripts/release-mode.test.mjs scripts/ghcr-updates.test.mjs scripts/validate-release-notes.test.mjs scripts/validate-release-assets.test.mjs scripts/release-workflow-policy.test.mjs scripts/validate-release-source.test.mjs scripts/assemble-release-feed.test.mjs scripts/build-release-app-packages.test.mjs scripts/android-beta-release.test.mjs
python3 -m unittest discover -s scripts -p 'test_accept_candidate_update.py'
if [[ $RELEASE_MODE == full && $mobile == true ]]; then
  (
    cd apps/api-python
    uv run --extra dev --locked ruff format --check \
      app/api/router.py app/db/seed.py app/modules/mobile \
      tests/contract/api/test_mobile_auth_contract.py \
      tests/contract/api/test_mobile_compatibility.py \
      tests/integration/modules/mobile tests/test_route_coverage.py \
      tests/test_sqlite_database.py
    uv run --extra dev --locked ruff check \
      app/api/router.py app/db/seed.py app/modules/mobile \
      tests/contract/api/test_mobile_auth_contract.py \
      tests/contract/api/test_mobile_compatibility.py \
      tests/integration/modules/mobile tests/test_route_coverage.py \
      tests/test_sqlite_database.py
    uv run --extra dev --locked mypy --follow-imports=skip app/modules/mobile
    # The full tag suite already collects both contract files.
    if [[ $GITHUB_REF_TYPE != tag ]]; then
      uv run --extra dev --locked pytest -q \
        tests/contract/api/test_mobile_compatibility.py \
        tests/contract/api/test_mobile_auth_contract.py
    fi
  )
  (
    cd apps/mobile
    python3 iosApp/verify_readium.py
    python3 -m unittest discover -s iosApp -p 'test_verify_readium.py'
    python3 ../../packages/reader-contracts/generate-reader-safety-policy.py --check
    python3 ../../packages/reader-contracts/generate-reader-progress-timing.py --check
    python3 ../../packages/reader-contracts/check-reader-safety-boundaries.py
    python3 -m unittest discover \
      -s ../../packages/reader-contracts/tests -p 'test_*.py'
    test ! -e package.json
    if find shared/src/commonMain -path '*/domain/*.kt' -print0 \
      | xargs -0 grep -nE '^import (android\.|java\.|io\.ktor\.|platform\.)'; then
      echo 'Domain code imports a platform or transport dependency.' >&2
      exit 1
    fi
    if find shared/src/commonMain -path '*/application/*.kt' -print0 \
      | xargs -0 grep -nE '^import .*\.infrastructure\.'; then
      echo 'Application code imports an infrastructure implementation.' >&2
      exit 1
    fi
    if git grep -nE '(android\.util\.Log|NSLog|(^|[[:space:]])(print|println))\(' -- \
      shared/src androidApp/src/main iosApp/ErmaoLibrary; then
      echo 'Production mobile source contains direct logging.' >&2
      exit 1
    fi
  )
fi

echo "Release and contract checks: $((SECONDS - started))s"
pnpm install --frozen-lockfile
started=$SECONDS
pnpm --filter @shuku/web lint
pnpm --filter @shuku/web typecheck
if [[ $RELEASE_MODE == code-only ]]; then
  pnpm --filter @shuku/web i18n:check
  (cd apps/web && pnpm exec tsx --test features/updates/application/confirm-update.test.ts features/updates/model/release-notes.test.ts)
  if grep -qx 'has_migrations=true' "$mode_file"; then
    (
      cd apps/api-python
      uv run --extra dev --locked pytest -q \
        tests/integration/modules/imports/test_book_task_shape_migration.py \
        tests/integration/modules/imports/test_book_task_backfill.py \
        tests/integration/modules/imports/test_book_scan_gate_migration.py \
        tests/integration/modules/imports/test_book_completion_migration.py \
        tests/integration/modules/imports/test_directory_member_cursor_migration.py \
        tests/integration/modules/imports/test_single_execution_task_migration.py \
        tests/integration/modules/imports/test_periodic_scan_admission_migration.py \
        tests/integration/modules/system/test_setting_json_migration.py \
        tests/integration/modules/imports/test_scan_gap_upgrade.py
    )
  fi
  exit 0
fi

pnpm --filter @shuku/web exec playwright install chromium webkit
pnpm --filter @shuku/web test
pnpm --filter @shuku/web i18n:check
echo "Web checks: $((SECONDS - started))s"
pnpm --filter @shuku/web build
started=$SECONDS
pnpm --filter @shuku/web conformance:reader-safety
uv run --project apps/api-python --locked python apps/api-python/tests/conformance/reader_safety_conformance.py \
  --output artifacts/reader-safety-conformance/backend.json
python3 packages/reader-contracts/verify-reader-safety-conformance.py \
  --require-consumer BACKEND \
  --require-consumer WEB \
  artifacts/reader-safety-conformance/backend.json \
  artifacts/reader-safety-conformance/web.json
FNOS_VALIDATE_ONLY=true bash scripts/build-fnos-package.sh
python3 -m unittest discover -s scripts -p 'test_container_entry.py'
python3 -m unittest discover -s scripts -p 'test_container_install.py'
python3 -m unittest discover -s scripts -p 'test_container_image.py'
echo "Conformance and packaging checks: $((SECONDS - started))s"

image=$(bash scripts/local-container-check.sh --build)
started=$SECONDS
backend_pid=
if [[ $GITHUB_REF_TYPE == tag ]]; then
  (
    cd apps/api-python
    command -v ffmpeg
    cmake -S ../../packages/reader-core/native/chapters -B ../../packages/reader-core/native/chapters/build -DCMAKE_BUILD_TYPE=Release
    cmake --build ../../packages/reader-core/native/chapters/build --config Release
    ctest --test-dir ../../packages/reader-core/native/chapters/build -C Release --output-on-failure
    # Keep committed SQLite writes, migrations and independent connections.
    # Only the temporary filesystem changes on hosts with sufficient shared memory.
    if [[ -w /dev/shm && -x /dev/shm ]] && [[ $(df -Pk /dev/shm | awk 'NR==2 { print $4 }') -ge 2097152 ]]; then
      test_tmp=$(mktemp -d /dev/shm/ermao-tests.XXXXXXXX)
      trap 'rm -rf -- "$test_tmp"' EXIT
      export TMPDIR="$test_tmp"
    fi
    uv run --extra dev --locked pytest -q -n 16 --dist=load --maxschedchunk=4 -o tmp_path_retention_policy=failed --durations=10
  ) &
  backend_pid=$!
fi

status=0
bash scripts/local-container-check.sh --image "$image" || status=$?
if [[ -n ${backend_pid:-} ]]; then
  wait "$backend_pid" || status=$?
fi
if ((status)); then exit "$status"; fi
echo "Backend and container checks: $((SECONDS - started))s"

if [[ $1 == android-beta ]] || grep -qx 'build_android=true' "$mode_file"; then
  git lfs install --local --skip-repo
  git lfs checkout 'apps/mobile/native/pdfium/artifacts/android/**'
  cd apps/mobile
  python3 native/pdfium/scripts/verify-lock.py --platform android
  ./gradlew --stacktrace \
    verifyMobileOfflineContract \
    verifyDesignTokens \
    :shared:testAndroidHostTest \
    :androidApp:testDebugUnitTest \
    :androidApp:lintDebug \
    :androidApp:assembleDebug
  if [[ $1 == android-beta ]]; then
    ./gradlew --stacktrace :androidApp:lintBeta -PbetaBuildNumber="${BETA_BUILD_NUMBER:?}"
  else
    ./gradlew --stacktrace :androidApp:lintRelease
  fi
  python3 ../../packages/reader-contracts/verify-reader-safety-conformance.py \
    --require-consumer KMP \
    shared/build/reports/reader-safety-conformance/kmp.json
  bash scripts/run-android-emulator-tests.sh
fi

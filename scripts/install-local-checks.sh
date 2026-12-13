#!/usr/bin/env bash
set -euo pipefail
hooks=$(git rev-parse --git-path hooks)
mkdir -p "$hooks"
for hook in pre-commit pre-push; do
  target="$hooks/$hook"
  if [[ -e $target ]] && ! grep -q '^# ermao-local-checks$' "$target"; then
    # Keep existing Git LFS and other hooks, including their stdin and arguments.
    if [[ -e $target.before-ermao ]]; then
      echo "Cannot preserve $target: backup exists" >&2
      exit 1
    fi
    mv "$target" "$target.before-ermao"
  fi
  cat > "$target" <<'HOOK'
#!/usr/bin/env bash
# ermao-local-checks
set -euo pipefail
if [[ -f scripts/local-check.sh ]]; then
  if [[ $0 == */pre-push ]]; then
    refs=$(mktemp)
    trap 'rm -f -- "$refs"' EXIT
    cat > "$refs"
    while read -r local_ref sha remote_ref old; do
      if [[ $remote_ref == refs/tags/v*.*.* && $local_ref != '(delete)' ]]; then
        bash scripts/local-check.sh "${remote_ref#refs/tags/}" "$sha" </dev/null
      fi
    done < "$refs"
    exec < "$refs"
    rm -f -- "$refs"
    trap - EXIT
  else
    bash scripts/local-check.sh
  fi
fi
if [[ -x $0.before-ermao ]]; then exec "$0.before-ermao" "$@"; fi
HOOK
  chmod +x "$target"
  echo "Installed $target"
done

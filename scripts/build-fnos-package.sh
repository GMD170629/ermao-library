#!/usr/bin/env bash
set -Eeuo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TEMPLATE_DIR="$ROOT_DIR/deploy/fnos"
APP_VERSION="${APP_VERSION:-$(node -p "require('$ROOT_DIR/package.json').version")}"
IMAGE_REFERENCE="gamersgu/shuku-starship-web:${APP_VERSION}"
FNPACK_BIN="${FNPACK_BIN:-fnpack}"
VALIDATE_ONLY="${FNOS_VALIDATE_ONLY:-false}"
OUTPUT_DIR="${OUTPUT_DIR:-$ROOT_DIR/dist/fnos}"
BUILD_ROOT="${BUILD_ROOT:-$ROOT_DIR/.fnos-build}"
APP_ID="${FNOS_APP_ID:-ermao-books}"
if [[ ! "$APP_ID" =~ ^[a-z][a-z0-9-]*$ ]]; then
  echo "Invalid FNOS_APP_ID" >&2
  exit 2
fi
PACKAGE_DIR="$BUILD_ROOT/$APP_ID"

if [[ ! "$APP_VERSION" =~ ^[0-9]+([.][0-9]+){0,2}(-[A-Za-z0-9._-]+)?$ ]]; then
  echo "Invalid APP_VERSION: $APP_VERSION" >&2
  exit 2
fi

if [ "$VALIDATE_ONLY" != "true" ] && [ "$VALIDATE_ONLY" != "false" ]; then
  echo "FNOS_VALIDATE_ONLY must be true or false" >&2
  exit 2
fi

if [ "$VALIDATE_ONLY" = "false" ] && ! command -v "$FNPACK_BIN" >/dev/null 2>&1; then
  echo "fnpack was not found. Set FNPACK_BIN or install it from https://developer.fnnas.com/docs/cli/fnpack/" >&2
  exit 1
fi

rm -rf "$BUILD_ROOT"
mkdir -p "$PACKAGE_DIR" "$OUTPUT_DIR"
cp -R "$TEMPLATE_DIR"/. "$PACKAGE_DIR"/
cp "$ROOT_DIR"/scripts/{fnos-gateway,unified-http-gateway}.mjs "$PACKAGE_DIR/app/docker/"

# An isolated installation needs its own fnOS account, Compose project and
# gateway prefix. Keep both packages on the same lifecycle and transport code.
if [ "$APP_ID" != ermao-books ]; then
  for file in manifest config/resource config/privilege app/ui/config app/docker/docker-compose.yaml cmd/library-mounts.py; do
    sed -i.bak -e "s/ermao-books/$APP_ID/g" -e 's/二毛图书/二毛图书（测试）/g' "$PACKAGE_DIR/$file"
    rm -f "$PACKAGE_DIR/$file.bak"
  done
fi

sed -i.bak "s|__APP_VERSION__|$APP_VERSION|g" "$PACKAGE_DIR/manifest"
sed -i.bak "s|__IMAGE_REFERENCE__|$IMAGE_REFERENCE|g" \
  "$PACKAGE_DIR/app/docker/docker-compose.yaml"
rm -f "$PACKAGE_DIR/manifest.bak" "$PACKAGE_DIR/app/docker/docker-compose.yaml.bak"

find "$PACKAGE_DIR/cmd" -type f -exec chmod 755 {} +
chmod 755 \
  "$PACKAGE_DIR/app/docker/prepare-storage.sh" \
  "$PACKAGE_DIR/app/docker/validate-port.sh"
for lifecycle_script in "$PACKAGE_DIR"/cmd/*; do
  # The Python entry is exercised below when rendering the initial project.
  if [[ "$lifecycle_script" == */library-mounts.py ]]; then continue; fi
  bash -n "$lifecycle_script"
done
bash -n "$PACKAGE_DIR/app/docker/prepare-storage.sh"
bash -n "$PACKAGE_DIR/app/docker/validate-port.sh"

# Keep the versioned template with the lifecycle scripts. Ship a ready-to-start
# project with no grants, regardless of the build machine's environment.
compose="$PACKAGE_DIR/app/docker/docker-compose.yaml"
cp "$compose" "$PACKAGE_DIR/cmd/web.compose"
TRIM_APPDEST="$PACKAGE_DIR/app" TRIM_DATA_ACCESSIBLE_PATHS='' \
  python3 -I "$PACKAGE_DIR/cmd/library-mounts.py" prepare
chmod 644 "$compose" "$PACKAGE_DIR/cmd/web.compose"

if grep -R -n -E '__APP_VERSION__|__IMAGE_REFERENCE__' "$PACKAGE_DIR"; then
  echo "fnOS package still contains unresolved template placeholders" >&2
  exit 1
fi

FNOS_APP_ID="$APP_ID" python3 - \
  "$PACKAGE_DIR/config/privilege" \
  "$PACKAGE_DIR/config/resource" \
  "$PACKAGE_DIR/app/ui/config" \
  "$PACKAGE_DIR/manifest" \
  "$PACKAGE_DIR/wizard/install" \
  "$PACKAGE_DIR/wizard/upgrade" \
  "$PACKAGE_DIR/wizard/config" <<'PY'
import json
import os
import re
import sys

app_id = os.environ["FNOS_APP_ID"]

(
    privilege_path,
    resource_path,
    ui_config_path,
    manifest_path,
    install_wizard_path,
    upgrade_wizard_path,
    config_wizard_path,
) = sys.argv[1:]

with open(privilege_path, encoding="utf-8") as file:
    privilege = json.load(file)
if privilege.get("defaults", {}).get("run-as") != "package":
    raise SystemExit("fnOS lifecycle scripts must run as the dedicated package user")
if privilege.get("join-groups"):
    raise SystemExit("fnOS package user must not retain unnecessary supplementary groups")

with open(resource_path, encoding="utf-8") as file:
    resource = json.load(file)
if "data-share" in resource:
    raise SystemExit("fnOS libraries must use user-authorized folders, not app shares")
projects = resource.get("docker-project", {}).get("projects", [])
if projects != [{"name": app_id, "path": "docker"}] or any(
    privilege.get(field) != app_id for field in ("username", "groupname")
):
    raise SystemExit("fnOS Docker project resource declaration is invalid")

with open(manifest_path, encoding="utf-8") as file:
    manifest = dict(
        line.rstrip("\n").split("=", 1)
        for line in file
        if line.strip() and not line.lstrip().startswith("#") and "=" in line
    )
minimum = manifest.get("os_min_version", "")
if not re.fullmatch(r"[0-9]+[.][0-9]+[.][0-9]+", minimum) or tuple(map(int, minimum.split("."))) < (1, 1, 3100):
    raise SystemExit("fnOS unified gateway requires os_min_version >= 1.1.3100")
if manifest.get("disable_authorization_path") != "false":
    raise SystemExit("fnOS folder authorization must be enabled in App settings")
if manifest.get("platform") != "all":
    raise SystemExit("fnOS package must support all published image architectures")
expected_metadata = {
    "maintainer": "六面体",
    "maintainer_url": "https://github.com/GMD170629/ermao-library",
    "distributor": "六面体",
    "distributor_url": "https://github.com/GMD170629/ermao-library",
}
metadata_errors = [
    f"{key}: expected {value!r}, got {manifest.get(key)!r}"
    for key, value in expected_metadata.items()
    if manifest.get(key) != value
]
if metadata_errors:
    raise SystemExit("Invalid fnOS publisher metadata:\n- " + "\n- ".join(metadata_errors))
for required_description_text in (
    "自托管",
    "书库管理",
    "EPUB",
    "漫画",
    "PDF",
    "家庭 NAS",
    "有声书",
    "多分轨",
    "倍速",
    "睡眠定时",
    "进度同步",
    "https://embook.xyz/",
    "核心功能",
    "https://www.bilibili.com/video/BV1r2KA6FEfL/",
    "154560969",
):
    if required_description_text not in manifest.get("desc", ""):
        raise SystemExit(f"fnOS description must explain {required_description_text!r}")

with open(ui_config_path, encoding="utf-8") as file:
    ui_config = json.load(file)
entry_id = manifest.get("desktop_applaunchname")
entries = ui_config.get(".url", {})
gateway_id = app_id + ".gateway"
if entry_id != app_id + ".main" or set(entries) != {entry_id, gateway_id}:
    raise SystemExit("fnOS requires one Web launcher and one hidden gateway")
entry = entries[entry_id]
expected_entry = {
    "title": manifest.get("display_name"),
    "icon": "images/icon_v2_{0}.png",
    "type": "url",
    "protocol": "http",
    "port": "${wizard_port}",
    "url": "/",
    "allUsers": True,
}
if entry.get("noDisplay", False) is not False or entry.get("control", {}).get("accessPerm") == "hidden":
    raise SystemExit("fnOS Web launcher must remain visible")
entry_errors = [
    f"{key}: expected {value!r}, got {entry.get(key)!r}"
    for key, value in expected_entry.items()
    if entry.get(key) != value
]
if entry_errors:
    raise SystemExit("Invalid fnOS desktop entry:\n- " + "\n- ".join(entry_errors))

gateway = entries[gateway_id]
prefix = "/app/" + manifest["appname"]
if (
    prefix != "/app/" + app_id
    or gateway.get("gatewayPrefix") != prefix
    or gateway.get("gatewaySocket") != "app.sock"
    or gateway.get("url") != prefix + "/api/health"
    or gateway.get("protocol") != ""
    or "port" in gateway
    or gateway.get("allUsers") is not True
    or gateway.get("noDisplay") is not True
    or gateway.get("control", {}).get("accessPerm") != "hidden"
    or gateway.get("fileTypes")
):
    raise SystemExit("Invalid fnOS mobile gateway registration")

expected_pattern = (
    r"^(102[4-9]|10[3-9][0-9]|1[1-9][0-9]{2}|[2-9][0-9]{3}|"
    r"[1-5][0-9]{4}|6[0-4][0-9]{3}|65[0-4][0-9]{2}|655[0-2][0-9]|6553[0-5])$"
)
for wizard_path in (install_wizard_path, upgrade_wizard_path, config_wizard_path):
    with open(wizard_path, encoding="utf-8") as file:
        steps = json.load(file)
    items = [item for step in steps for item in step.get("items", [])]
    fields = [item["field"] for item in items if "field" in item]
    expected_fields = ["wizard_port"] if wizard_path == config_wizard_path else [
        "wizard_install_mode", "wizard_port"
    ]
    if fields != expected_fields:
        raise SystemExit(f"Unexpected fnOS wizard fields in {wizard_path}: {fields}")
    visible = [step["stepTitle"] for step in steps]
    for item in items:
        visible.extend([item.get("label", ""), item.get("helpText", "")])
        visible.extend(option["label"] for option in item.get("options", []))
        visible.extend(rule["message"] for rule in item.get("rules", []))
    if any(re.search(r"[A-Za-z]", text) for text in visible):
        raise SystemExit(f"{wizard_path} must use Chinese prompts")
    help_text = " ".join(item.get("helpText", "") for item in items)
    if "可访问的文件" not in help_text:
        raise SystemExit(f"{wizard_path} must explain where to authorize folders")
    port_item = next((item for item in items if item.get("field") == "wizard_port"), None)
    if port_item is None or port_item.get("initValue") != "3000":
        raise SystemExit(f"{wizard_path} must collect wizard_port with a 3000 default")
    patterns = [rule.get("pattern") for rule in port_item.get("rules", []) if "pattern" in rule]
    if expected_pattern not in patterns:
        raise SystemExit(f"{wizard_path} does not constrain wizard_port to 1024-65535")
    mode_item = next(
        (item for item in items if item.get("field") == "wizard_install_mode"), None
    )
    if wizard_path == config_wizard_path:
        if mode_item is not None:
            raise SystemExit("fnOS settings must not offer an application data reset")
        continue
    if (
        mode_item is None
        or mode_item.get("type") != "radio"
        or mode_item.get("initValue") != "update"
        or [option.get("value") for option in mode_item.get("options", [])]
        != ["fresh", "update"]
        or not any(rule.get("required") is True for rule in mode_item.get("rules", []))
    ):
        raise SystemExit(f"{wizard_path} must require fresh/update with an update default")
    for required_text in ("清空应用数据", "不备份", "原书", "更新保留数据"):
        if required_text not in help_text:
            raise SystemExit(f"{wizard_path} must explain {required_text!r}")
PY

if ! grep -Fq "image: $IMAGE_REFERENCE" "$compose" || \
   ! grep -Fq "FNOS_APP_ID: $APP_ID" "$compose" || \
   ! grep -Fq 'user: "${TRIM_UID}:${TRIM_GID}"' "$compose" || \
   ! grep -Fq '${TRIM_PKGVAR}/storage:/app/storage' "$compose" || \
   ! grep -Fq 'org.ermao.fnos.folders:' "$compose" || \
   grep -Eq 'MONITOR_ROOT|@FOLDERS_HASH@|SELECTED_FOLDERS|/libraries/' "$compose"; then
  echo "fnOS Compose is missing the versioned image, package user, or required data mounts" >&2
  exit 1
fi

if grep -Eq '^[[:space:]]*platform:[[:space:]]*(linux/)?(amd64|arm64)' "$compose"; then
  echo "fnOS Compose must select the image architecture automatically" >&2
  exit 1
fi

if grep -R -n -E 'TRIM_DATA_SHARE_PATHS|wizard_library_read_only|wizard_library_path|run-as["'"'"':[:space:]]+root' \
  "$PACKAGE_DIR/cmd" "$PACKAGE_DIR/app" "$PACKAGE_DIR/config"; then
  echo "fnOS package still contains root or legacy library settings" >&2
  exit 1
fi

for callback in install_callback config_callback upgrade_callback; do
  if grep -Eq 'sudo|docker[[:space:]]+(info|compose|ps|inspect)|force-recreate' \
    "$PACKAGE_DIR/cmd/$callback"; then
    echo "fnOS $callback must not manage Docker directly" >&2
    exit 1
  fi
  if ! grep -Fq 'validate-port.sh' "$PACKAGE_DIR/cmd/$callback"; then
    echo "fnOS $callback does not validate the configured host port" >&2
    exit 1
  fi
  if ! grep -Fq 'prepare-storage.sh' "$PACKAGE_DIR/cmd/$callback"; then
    echo "fnOS $callback does not prepare persistent storage" >&2
    exit 1
  fi
done

if ! cmp -s "$PACKAGE_DIR/ICON.PNG" "$PACKAGE_DIR/app/ui/images/icon_64.png" || \
   ! cmp -s "$PACKAGE_DIR/ICON_256.PNG" "$PACKAGE_DIR/app/ui/images/icon_256.png" || \
   ! cmp -s "$PACKAGE_DIR/ICON.PNG" "$PACKAGE_DIR/app/ui/images/icon_v2_64.png" || \
   ! cmp -s "$PACKAGE_DIR/ICON_256.PNG" "$PACKAGE_DIR/app/ui/images/icon_v2_256.png"; then
  echo "fnOS package icons are not synchronized" >&2
  exit 1
fi

port_validation_log="$BUILD_ROOT/port-validation.log"
for valid_port in 1024 3000 65535; do
  wizard_port="$valid_port" TRIM_TEMP_LOGFILE="$port_validation_log" \
    bash "$PACKAGE_DIR/app/docker/validate-port.sh"
done

storage_validation_root="$BUILD_ROOT/storage-validation"
TRIM_PKGVAR="$storage_validation_root" \
  bash "$PACKAGE_DIR/app/docker/prepare-storage.sh"
for storage_subdirectory in \
  database covers indexes logs secrets; do
  if [ ! -d "$storage_validation_root/storage/$storage_subdirectory" ]; then
    echo "fnOS storage preparation did not create $storage_subdirectory" >&2
    exit 1
  fi
done
for invalid_port in 0 80 1023 65536 not-a-port; do
  if wizard_port="$invalid_port" TRIM_TEMP_LOGFILE="$port_validation_log" \
    bash "$PACKAGE_DIR/app/docker/validate-port.sh"; then
    echo "fnOS port validation accepted invalid port: $invalid_port" >&2
    exit 1
  fi
done

FNOS_APP_ID="$APP_ID" FNOS_TEMPLATE_DIR="$PACKAGE_DIR" python3 "$ROOT_DIR/scripts/test_fnos_installation.py"
FNOS_APP_ID="$APP_ID" FNOS_TEMPLATE_DIR="$PACKAGE_DIR" node --test "$ROOT_DIR/scripts/fnos-gateway.test.mjs"

if command -v docker >/dev/null 2>&1 && docker compose version >/dev/null 2>&1; then
  validation_dir="$BUILD_ROOT/validation"
  mkdir -p "$validation_dir/var" "$validation_dir/docker" "$validation_dir/a/books" "$validation_dir/b/books"
  TRIM_APPDEST="$validation_dir" \
    TRIM_DATA_ACCESSIBLE_PATHS="$validation_dir/a/books:$validation_dir/b/books" \
    python3 -I "$PACKAGE_DIR/cmd/library-mounts.py" prepare
  for project in "$compose" "$validation_dir/docker/docker-compose.yaml"; do
    TRIM_PKGVAR="$validation_dir/var" TRIM_APPDEST="$validation_dir" \
    TRIM_UID=1000 TRIM_GID=1000 wizard_port=13021 \
      docker compose -f "$project" config --format json > "$validation_dir/project.json"
    python3 - "$validation_dir" "$project" "$compose" "$APP_ID" <<'PY'
import json
import sys
from pathlib import Path

directory, project, initial = map(Path, sys.argv[1:4])
config = json.loads((directory / "project.json").read_text())
services = config["services"]
if set(services) != {"web", "gateway"}:
    raise SystemExit("fnOS Compose services do not match the expected topology")
gateway = services["gateway"]
web_host = f"{sys.argv[4]}-web"
networks = config.get("networks", {})
network = networks.get("default", {})
if (
    set(networks) != {"default"}
    or network.get("name") != "trim-default"
    or network.get("external") is not True
    or network.get("ipam")
    or any(set(service.get("networks", {})) != {"default"} for service in services.values())
    or web_host not in (services["web"]["networks"]["default"] or {}).get("aliases", [])
    or gateway["environment"].get("FNOS_WEB_HOST") != web_host
):
    raise SystemExit("fnOS services must share trim-default and use the application Web alias")
ports = services["web"].get("ports", [])
if len(ports) != 1 or (
    ports[0].get("host_ip"), str(ports[0]["published"]), ports[0]["target"], ports[0]["protocol"]
) != ("0.0.0.0", "13021", 3000, "tcp"):
    raise SystemExit("fnOS Web must publish only the selected TCP port on IPv4")
identity = ("bind", str(directory / "var/fnos-identity"), "/run/ermao-identity", True)
if (
    gateway["image"] != services["web"]["image"]
    or gateway["user"] != services["web"]["user"]
    or gateway.get("ports")
    or gateway["command"] != ["node", "/run/ermao-fnos/docker/fnos-gateway.mjs"]
    or [(v["type"], v["source"], v["target"], bool(v.get("read_only")))
        for v in gateway["volumes"]] != [("bind", str(directory), "/run/ermao-fnos", False), identity]
    or any(s["environment"]["FNOS_IDENTITY_DIR"] != identity[2] for s in services.values())
):
    raise SystemExit("fnOS gateway requires the application socket and read-only installation key")
volumes = services["web"]["volumes"]
expected = {"/app/storage": str(directory / "var/storage"), identity[2]: identity[1]}
if project != initial:
    for folder in ("a/books", "b/books"):
        source = str(directory / folder)
        expected["/libraries" + source] = source
if {v["target"]: v["source"] for v in volumes} != expected or any(
    v["type"] != "bind" or bool(v.get("read_only")) != (v["target"] == identity[2]) for v in volumes
):
    raise SystemExit("fnOS Compose mounts must follow the selected folders and fnOS ACLs")
PY
  done
fi

if [ "$VALIDATE_ONLY" = "true" ]; then
  echo "Validated fnOS package template: $PACKAGE_DIR"
  exit 0
fi

(
  cd "$PACKAGE_DIR"
  "$FNPACK_BIN" build
)

artifact="$(find "$BUILD_ROOT" -maxdepth 3 -type f -name '*.fpk' -print -quit)"
if [ -z "$artifact" ]; then
  echo "fnpack completed without producing an .fpk artifact" >&2
  exit 1
fi

# fnpack aligns fields and adds a checksum. Compare the declared version by value.
if ! tar -xOzf "$artifact" manifest | awk -F '[[:space:]]*=[[:space:]]*' '$1 == "os_min_version" {print $2}' |
    cmp -s - <(sed -n 's/^os_min_version=//p' "$PACKAGE_DIR/manifest"); then
  echo "Built fnOS package lost or changed os_min_version" >&2
  exit 1
fi
if ! cmp -s "$PACKAGE_DIR/ICON.PNG" <(tar -xOzf "$artifact" ICON.PNG) || \
   ! cmp -s "$PACKAGE_DIR/ICON_256.PNG" <(tar -xOzf "$artifact" ICON_256.PNG); then
  echo "Built fnOS artifact does not contain the current package icons" >&2
  exit 1
fi
for member in ui/config docker/docker-compose.yaml docker/fnos-gateway.mjs docker/unified-http-gateway.mjs docker/prepare-identity.py; do
  if ! tar -xOzf "$artifact" app.tgz | tar -xOzf - "$member" | cmp -s "$PACKAGE_DIR/app/$member" -; then
    echo "Built fnOS app is missing or changed $member" >&2
    exit 1
  fi
done

destination="$OUTPUT_DIR/$APP_ID-${APP_VERSION}-all.fpk"
cp "$artifact" "$destination"

echo "Built fnOS package: $destination"

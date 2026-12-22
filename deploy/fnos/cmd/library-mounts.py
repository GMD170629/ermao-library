"""Apply fnOS folder grants to the ermao-books Compose project."""

from __future__ import annotations

import fcntl
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
import traceback
from pathlib import Path

PROJECT = "ermao-books"
TEMPLATE = Path(__file__).with_name("web.compose")
APP_SHARE = re.compile(
    r"^/(?:vol[0-9]+/@appshare|var/apps/[^/]+/share|shuku\.library)(?:/|$)"
)


def selected_folders() -> list[str]:
    selected: set[str] = set()
    for raw in os.environ.get("TRIM_DATA_ACCESSIBLE_PATHS", "").split(":"):
        if not raw:
            continue
        if not raw.startswith("/") or ".." in raw.split("/"):
            raise ValueError("Invalid fnOS folder list")
        path = os.path.normpath("/" + raw.lstrip("/"))
        if not APP_SHARE.match(path):
            selected.add(path)

    # Nested binds hide the parent in the reader's directory picker. One bind
    # exposes both at their original relative paths, with the same fnOS ACLs.
    return sorted(
        path
        for path in selected
        if not any(str(parent) in selected for parent in Path(path).parents)
    )


def fingerprint(paths: list[str]) -> str:
    # Invalidate the old dual-stack label even when folders and port are unchanged.
    return hashlib.sha256(b"ipv4:" + json.dumps(paths).encode("ascii")).hexdigest()


def compose_path(path: str) -> str:
    # Escape Compose interpolation and quote the YAML scalar separately.
    return json.dumps(path.replace("$", "$$"), ensure_ascii=False)


def render_compose(paths: list[str]) -> str:
    entries = []
    for path in paths:
        if os.path.realpath(path) != path or (
            os.path.exists(path) and not os.path.isdir(path)
        ):
            raise ValueError("Expected a direct fnOS directory")
        entries.append(
            "      - type: bind\n"
            f"        source: {compose_path(path)}\n"
            f"        target: {compose_path('/libraries' + path)}\n"
            "        bind:\n"
            "          create_host_path: false\n"
        )
    template = TEMPLATE.read_text(encoding="utf-8")
    return template.replace("@FOLDERS_HASH@", fingerprint(paths)).replace(
        "      # SELECTED_FOLDERS\n", "".join(entries)
    )


def project_directory() -> Path:
    return Path(os.environ["TRIM_APPDEST"]) / "docker"


def prepare() -> None:
    # Installation and configuration callbacks run without Docker access.
    output = project_directory() / "docker-compose.yaml"
    content = render_compose(selected_folders())
    if output.is_file() and output.read_text(encoding="utf-8") == content:
        return
    with tempfile.NamedTemporaryFile(
        "w", encoding="utf-8", dir=output.parent, delete=False
    ) as temporary:
        try:
            temporary.write(content)
            temporary.flush()
            os.replace(temporary.name, output)
        finally:
            Path(temporary.name).unlink(missing_ok=True)


def check_running() -> int:
    # fnOS can change folder grants without calling the settings wizard.
    # Only apply changes to the running service. Never start it from status.
    result = subprocess.run(
        [
            "docker",
            "ps",
            "--all",
            "--filter",
            f"label=com.docker.compose.project={PROJECT}",
            "--format",
            '{{.State}} {{.Label "com.docker.compose.service"}} '
            '{{.Networks}} {{.Label "org.ermao.fnos.folders"}}',
        ],
        stdout=subprocess.PIPE,
        check=True,
        text=True,
    )
    live: dict[str, tuple[bool, str]] = {}
    for line in result.stdout.splitlines():
        state, _, details = line.partition(" ")
        service, _, details = details.partition(" ")
        if state != "running" or service not in {"web", "gateway"}:
            continue
        if service in live:
            raise ValueError("Unexpected fnOS container identity")
        networks, _, label = details.partition(" ")
        live[service] = "trim-default" in networks.split(","), label
    if "web" not in live:
        return 3
    # Previous official packages have the same project/service and no folder label.
    web_connected, label = live["web"]
    if label and not re.fullmatch(r"[0-9a-f]{64}-[0-9]+", label):
        raise ValueError("Unexpected fnOS container identity")

    port = os.environ["wizard_port"]
    paths = selected_folders()
    services = []
    if not web_connected or label != f"{fingerprint(paths)}-{port}":
        services.append("web")
    if "gateway" in live and not live["gateway"][0]:
        services.append("gateway")
    if not services:
        return 0

    # Use the packaged template in cmd, never the mutable copy in the app directory.
    variables = {
        key: os.environ[key]
        for key in ("TRIM_UID", "TRIM_GID", "TRIM_PKGVAR", "TRIM_APPDEST", "PATH")
    }
    if not (
        port.isascii()
        and port.isdecimal()
        and variables["TRIM_UID"].isdecimal()
        and variables["TRIM_GID"].isdecimal()
        and os.path.isabs(variables["TRIM_PKGVAR"])
        and os.path.isabs(variables["TRIM_APPDEST"])
    ):
        raise ValueError("Invalid fnOS runtime settings")
    variables["wizard_port"] = port
    subprocess.run(
        [
            "docker",
            "compose",
            "--env-file",
            "/dev/null",
            "--project-directory",
            str(project_directory()),
            "-p",
            PROJECT,
            "-f",
            "-",
            "up",
            "-d",
            "--no-deps",
            *services,
        ],
        input=render_compose(paths),
        text=True,
        check=True,
        env=variables,
    )
    return 0


def main(action: str) -> int:
    with TEMPLATE.open("rb") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        if action == "prepare":
            prepare()
            return 0
        if action == "status":
            return check_running()
        raise ValueError("Unknown fnOS lifecycle action")


if __name__ == "__main__":
    try:
        sys.exit(main(sys.argv[1]))
    except (KeyError, OSError, ValueError, subprocess.CalledProcessError):
        traceback.print_exc()
        message = (
            "Check folder access and Docker in fnOS, then restart the app."
            if os.environ.get("TRIM_SYS_LANGUAGE", "").startswith("en")
            else "请检查飞牛的文件夹授权和容器运行状态，然后重启应用。"
        )
        log = Path(os.environ.get("TRIM_TEMP_LOGFILE") or "/dev/stderr")
        log.write_text(message + "\n", encoding="utf-8")
        sys.exit(1)

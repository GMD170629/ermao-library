"""Keep signing material on the NAS, outside application backups and the FPK."""
import hashlib
import os
import pwd
import secrets
import tempfile
from pathlib import Path


def publish(directory: Path, name: str, data: bytes) -> None:
    with tempfile.NamedTemporaryFile(dir=directory, delete=False) as file:
        file.write(data)
    os.replace(file.name, directory / name)


def prepare() -> None:
    directory = Path(os.environ["TRIM_PKGVAR"]) / "fnos-identity"
    directory.mkdir(mode=0o700, exist_ok=True)
    if directory.is_symlink():
        raise ValueError("Invalid fnOS identity directory")
    directory.chmod(0o700)

    # An installation moved to another NAS must establish its own bindings.
    machine = Path("/etc/machine-id")
    host = hashlib.sha256(machine.read_bytes().strip()).digest() if machine.is_file() else b""
    key, marker = directory / "gateway.key", directory / "host"
    if not key.exists() or not marker.exists() or marker.read_bytes() != host:
        publish(directory, key.name, secrets.token_bytes(32))
        publish(directory, marker.name, host)
    if key.is_symlink() or key.stat().st_size != 32:
        raise ValueError("Invalid fnOS signing key")
    key.chmod(0o600)
    # Resolve these on the host. The image's www-data UID need not match fnOS.
    peers = {0}
    for name in ("www-data", "nginx"):
        try:
            account = pwd.getpwnam(name)
        except KeyError:
            continue
        if account.pw_shell.endswith(("/nologin", "/false")):
            peers.add(account.pw_uid)
    publish(directory, "peers", ",".join(map(str, sorted(peers))).encode("ascii"))


if __name__ == "__main__":
    prepare()

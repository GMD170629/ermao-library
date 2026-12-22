"""Exercise the packaged fnOS lifecycle in isolated directories without a NAS."""

from __future__ import annotations

import hashlib
import os
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

SOURCE = Path(__file__).resolve().parents[1] / "deploy" / "fnos"
TEMPLATE = Path(os.environ.get("FNOS_TEMPLATE_DIR", SOURCE)).resolve()


class FnosInstallationTests(unittest.TestCase):
    def setUp(self) -> None:
        self.temporary = tempfile.TemporaryDirectory(prefix="fnos-install-test-")
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.app = shutil.copytree(TEMPLATE / "app", self.root / "app")
        self.cmd = shutil.copytree(TEMPLATE / "cmd", self.root / "cmd")
        self.compose = self.app / "docker" / "docker-compose.yaml"
        if TEMPLATE == SOURCE:
            # Mirror the build step for direct test runs against the source tree.
            shutil.copyfile(self.compose, self.cmd / "web.compose")
        self.package_var = self.root / "var"
        self.storage = self.package_var / "storage"
        self.library = self.root / "library"
        self.etc = self.root / "etc"
        self.bin = self.root / "bin"
        for directory in (self.storage, self.library, self.etc, self.bin):
            directory.mkdir(parents=True)
        self.database = self.storage / "database" / "library.db"
        self.database.parent.mkdir()
        self.database.write_bytes(b"existing database")
        (self.storage / ".settings").write_bytes(b"hidden settings")
        (self.library / "book.epub").write_bytes(b"original publication")
        (self.etc / "config").write_bytes(b"fnOS configuration")
        self.log = self.root / "error.log"
        self.docker_calls = self.root / "docker.calls"
        self.environment = {
            key: value
            for key, value in os.environ.items()
            if not key.startswith(("TRIM_", "wizard_"))
        }
        self.environment.update(
            PATH=f"{self.bin}:{os.environ['PATH']}",
            TRIM_APPDEST=str(self.app),
            TRIM_UID="969",
            TRIM_GID="901",
            TRIM_PKGVAR=str(self.package_var),
            TRIM_PKGETC=str(self.etc),
            TRIM_DATA_ACCESSIBLE_PATHS=str(self.library),
            TRIM_OLD_APPVER="1.0.0",
            TRIM_APPVER="1.0.1",
            TRIM_SYS_LANGUAGE="en-US",
            TRIM_TEMP_LOGFILE=str(self.log),
            wizard_install_mode="update",
            wizard_port="3000",
            TEST_DOCKER_CALLS=str(self.docker_calls),
            TEST_CONTAINER_STATES="exited",
            TEST_FOLDER_LABEL="",
            TEST_DOCKER_EXIT="0",
        )
        self.write_executable(
            "docker",
            r"""#!/bin/bash
set -eu
root="$(dirname "$(dirname "$0")")"
if [ "$1" = ps ]; then
  printf '%s\n' "$*" >> "$TEST_DOCKER_CALLS"
  test "$*" = 'ps --all --filter label=com.docker.compose.project=ermao-books --format {{.State}} {{.Label "com.docker.compose.service"}} {{.Networks}} {{.Label "org.ermao.fnos.folders"}}'
  while read -r state; do
    printf '%s web %s %s\n' "$state" "${TEST_WEB_NETWORK:-trim-default}" "$TEST_FOLDER_LABEL"
  done <<< "$TEST_CONTAINER_STATES"
  printf '%s gateway %s\n' "${TEST_GATEWAY_STATE:-running}" "${TEST_GATEWAY_NETWORK:-trim-default}"
  exit "$TEST_DOCKER_EXIT"
fi
printf '%s\n' "$*" >> "$root/docker.calls"
prefix="compose --env-file /dev/null --project-directory $root/app/docker -p ermao-books -f - up -d --no-deps"
case "$*" in
  "$prefix web"|"$prefix gateway"|"$prefix web gateway") ;;
  *) exit 1 ;;
esac
test "$TRIM_UID:$TRIM_GID" = 969:901
test "$TRIM_APPDEST" = "$root/app"
test -z "${wizard_library_read_only:-}${TRIM_DATA_SHARE_PATHS:-}${TRIM_API_TOKEN:-}"
cat > "$root/applied.yaml"
test ! -f "$root/fail-compose"
""".replace("ermao-books", os.environ.get("FNOS_APP_ID", "ermao-books")),
        )

    def write_executable(self, name: str, source: str) -> None:
        executable = self.bin / name
        executable.write_text(source, encoding="utf-8")
        executable.chmod(0o755)

    def invoke(self, script: str, *arguments: str) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            ["bash", str(self.cmd / script), *arguments],
            env=self.environment,
            cwd=self.root,
            capture_output=True,
            text=True,
            timeout=15,
            check=False,
        )

    def assert_originals_preserved(self) -> None:
        self.assertEqual(
            (self.library / "book.epub").read_bytes(), b"original publication"
        )
        self.assertEqual((self.etc / "config").read_bytes(), b"fnOS configuration")

    def assert_storage_preserved(self) -> None:
        self.assertEqual(self.database.read_bytes(), b"existing database")
        self.assertEqual((self.storage / ".settings").read_bytes(), b"hidden settings")
        self.assert_originals_preserved()

    def assert_success(self, result: subprocess.CompletedProcess[str]) -> None:
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def folder_label(self, compose: str) -> str:
        match = re.search(
            r'org\.ermao\.fnos\.folders: "([0-9a-f]{64})-\$\{wizard_port\}"', compose
        )
        self.assertIsNotNone(match)
        assert match is not None
        return f"{match[1]}-{self.environment['wizard_port']}"

    def settings(self, *folders: Path) -> str:
        self.environment["TRIM_DATA_ACCESSIBLE_PATHS"] = ":".join(map(str, folders))
        self.assert_success(self.invoke("config_callback"))
        return self.compose.read_text(encoding="utf-8")

    def test_gateway_identity_outside_storage_survives_updates(self) -> None:
        self.settings()
        directory = self.package_var / "fnos-identity"
        key = directory / "gateway.key"
        original = key.read_bytes()
        self.assertEqual(len(original), 32)
        self.assertEqual(directory.stat().st_mode & 0o777, 0o700)
        self.assertEqual(key.stat().st_mode & 0o777, 0o600)
        self.assertIn("0", (directory / "peers").read_text().split(","))
        self.settings(self.library)
        self.assertEqual(key.read_bytes(), original)
        (directory / "host").write_bytes(b"different NAS")
        self.settings()
        self.assertNotEqual(key.read_bytes(), original)
        self.assert_storage_preserved()

    def test_multiple_folders_follow_fnos_permissions_and_keep_their_paths(
        self,
    ) -> None:
        first = self.library / "Books"
        second = self.root / "书库 $5" / "Books"
        child = first / "分卷"
        child.mkdir(parents=True)
        second.mkdir(parents=True)
        self.environment.update(
            wizard_library_read_only="true",
            wizard_library_path="/vol2/obsolete",
            TRIM_DATA_SHARE_PATHS="/vol1/@appshare/shuku.library",
        )
        both = self.settings(
            first, second, first, child, Path("/vol1/@appshare/shuku.library")
        )
        self.assertEqual(both.count("type: bind"), 2)
        self.assertEqual(both.count("create_host_path: false"), 2)
        for folder in (first, second):
            quoted = str(folder).replace("$", "$$")
            self.assertIn(f'source: "{quoted}"', both)
            self.assertIn(f'target: "/libraries{quoted}"', both)
        identity_mount = "${TRIM_PKGVAR}/fnos-identity:/run/ermao-identity:ro"
        self.assertEqual(both.count(identity_mount), 2)
        for forbidden in (
            "read_only",
            ":ro",
            "wizard_library",
            "obsolete",
            "@appshare",
        ):
            self.assertNotIn(forbidden, both.replace(identity_mount, ""))
        self.environment.pop("wizard_library_read_only")
        self.assertEqual(self.settings(second, first), both)
        self.assertFalse(self.docker_calls.exists())
        self.assert_storage_preserved()

    def test_install_upgrade_and_revoke_never_use_app_shares(self) -> None:
        self.environment["TRIM_DATA_SHARE_PATHS"] = "/vol2/@appshare/shuku.library"
        for script in ("install_callback", "upgrade_callback"):
            self.assert_success(self.invoke(script))
            self.assertIn(
                f'target: "/libraries{self.library}"', self.compose.read_text()
            )
        empty = self.settings()
        self.assertNotIn("/libraries", empty)
        self.assertNotIn("shuku.library", empty)
        self.assertIn("${TRIM_PKGVAR}/storage:/app/storage", empty)
        self.assertEqual(empty, self.settings(Path("/var/apps/other/share/ebooks")))
        self.assertFalse(self.docker_calls.exists())
        self.assert_storage_preserved()

    def test_invalid_grant_does_not_replace_compose_or_reset_storage(self) -> None:
        initial = self.settings(self.library)
        alias = self.root / "alias"
        alias.symlink_to("/vol1/@appshare/other", target_is_directory=True)
        self.environment.update(wizard_install_mode="fresh")
        for invalid in (
            "relative",
            "/vol1/books/../other",
            alias,
            self.library / "book.epub",
        ):
            self.environment["TRIM_DATA_ACCESSIBLE_PATHS"] = str(invalid)
            for script in ("install_callback", "upgrade_callback", "config_callback"):
                with self.subTest(script=script, folder=invalid):
                    self.assertEqual(self.invoke(script).returncode, 1)
                    self.assertEqual(self.compose.read_text(), initial)
                    self.assert_storage_preserved()

    def test_running_service_only_recreated_when_mounts_or_port_change(self) -> None:
        initial = self.settings(self.library)
        applied = self.root / "applied.yaml"
        self.environment.update(
            TEST_CONTAINER_STATES="running",
            TEST_FOLDER_LABEL=self.folder_label(initial),
            wizard_library_read_only="true",
            TRIM_API_TOKEN="test-only",
        )
        self.assert_success(self.invoke("main", "status"))
        self.assertFalse(applied.exists())
        self.environment["TRIM_DATA_ACCESSIBLE_PATHS"] += f":{self.etc}"
        self.assert_success(self.invoke("main", "status"))
        both = applied.read_text()
        self.assertIn(f'target: "/libraries{self.etc}"', both)
        self.assertNotIn("read_only", both)
        self.environment.update(
            TEST_FOLDER_LABEL=self.folder_label(both),
            TRIM_DATA_ACCESSIBLE_PATHS=f"{self.etc}:{self.library}",
            wizard_library_read_only="false",
        )
        self.assert_success(self.invoke("main", "status"))
        self.assertEqual(self.docker_calls.read_text().count("compose --env-file"), 1)
        self.environment["wizard_port"] = "3001"
        self.assert_success(self.invoke("main", "status"))
        self.assertEqual(self.docker_calls.read_text().count("compose --env-file"), 2)
        self.environment["TEST_FOLDER_LABEL"] = self.folder_label(both)
        self.environment.pop("TRIM_DATA_ACCESSIBLE_PATHS")
        self.assert_success(self.invoke("main", "status"))
        self.assertNotIn("/libraries", applied.read_text())
        self.assert_storage_preserved()

    def test_same_port_upgrade_replaces_dual_stack_binding_once(self) -> None:
        legacy = hashlib.sha256(b"[]").hexdigest()
        self.environment.update(
            wizard_port="13021", TEST_CONTAINER_STATES="running",
            TEST_FOLDER_LABEL=f"{legacy}-13021", TRIM_DATA_ACCESSIBLE_PATHS="",
        )
        self.assert_success(self.invoke("upgrade_callback"))
        self.assert_success(self.invoke("main", "status"))
        applied = (self.root / "applied.yaml").read_text()
        self.assertEqual(applied, self.compose.read_text())
        self.assertIn('"0.0.0.0:${wizard_port:?请设置访问端口}:3000"', applied)
        self.environment["TEST_FOLDER_LABEL"] = self.folder_label(applied)
        self.assert_success(self.invoke("main", "status"))
        self.assertEqual(self.docker_calls.read_text().count("compose --env-file"), 1)
        self.assert_storage_preserved()

    def test_network_upgrade_with_unchanged_folders_and_port(self) -> None:
        initial = self.settings(self.library)
        self.environment.update(
            TEST_CONTAINER_STATES="running", TEST_FOLDER_LABEL=self.folder_label(initial)
        )
        for web, gateway, state, expected in (
            ("old_default", "old_default", "running", "web gateway"),
            ("trim-default", "old_default", "running", "gateway"),
            ("old_default", "old_default", "exited", "web"),
        ):
            with self.subTest(web=web, gateway=state):
                self.environment.update(
                    TEST_WEB_NETWORK=web, TEST_GATEWAY_NETWORK=gateway, TEST_GATEWAY_STATE=state
                )
                self.assert_success(self.invoke("main", "status"))
                self.assertTrue(self.docker_calls.read_text().endswith(f"--no-deps {expected}\n"))
                self.assertEqual((self.root / "applied.yaml").read_text(), initial)
        self.environment.update(
            TEST_WEB_NETWORK="trim-default", TEST_GATEWAY_NETWORK="trim-default",
            TEST_GATEWAY_STATE="running",
        )
        self.assert_success(self.invoke("main", "status"))
        self.assertEqual(self.docker_calls.read_text().count("compose --env-file"), 3)
        self.assert_storage_preserved()

    def test_legacy_service_and_failed_recreation(self) -> None:
        self.environment["TEST_CONTAINER_STATES"] = "running"
        (self.root / "fail-compose").touch()
        self.assertEqual(self.invoke("main", "status").returncode, 1)
        self.assertIn("folder access", self.log.read_text())
        (self.root / "fail-compose").unlink()
        self.assert_success(self.invoke("main", "status"))
        self.assertIn(
            f'target: "/libraries{self.library}"',
            (self.root / "applied.yaml").read_text(),
        )
        self.assert_storage_preserved()

    def test_legacy_update_is_rejected_in_both_entrypoints_and_callbacks(self) -> None:
        self.environment.update(TRIM_OLD_APPVER="0.9.0", TRIM_APPVER="1.0.0")
        for script in (
            "install_init",
            "upgrade_init",
            "install_callback",
            "upgrade_callback",
        ):
            for locale, message in (
                ("zh-CN", "旧版无法直接更新"),
                ("en-US", "cannot be upgraded automatically to v1"),
            ):
                with self.subTest(script=script, locale=locale):
                    self.environment["TRIM_SYS_LANGUAGE"] = locale
                    self.assertEqual(self.invoke(script).returncode, 1)
                    self.assertIn(message, self.log.read_text(encoding="utf-8"))
                    self.assert_storage_preserved()
                    self.assertFalse(self.docker_calls.exists())

    def test_fresh_preflight_does_not_require_installed_files_or_erase_storage(
        self,
    ) -> None:
        self.environment.update(
            TRIM_APPDEST=str(self.root / "not-installed"),
            TRIM_OLD_APPVER="0.9.0",
            TRIM_APPVER="1.0.0",
            wizard_install_mode="fresh",
        )
        for script in ("install_init", "upgrade_init"):
            self.assert_success(self.invoke(script))
            self.assert_storage_preserved()
        self.assertFalse(self.docker_calls.exists())

    def test_update_preserves_storage_without_querying_docker(self) -> None:
        self.environment["TEST_DOCKER_EXIT"] = "1"
        for script in (
            "install_init",
            "upgrade_init",
            "install_callback",
            "upgrade_callback",
        ):
            self.assert_success(self.invoke(script))
            self.assert_storage_preserved()
        self.assertFalse(self.docker_calls.exists())

    def test_fresh_callbacks_reset_contents_and_preserve_library_symlink_targets(
        self,
    ) -> None:
        self.environment.update(
            TRIM_OLD_APPVER="0.9.0", TRIM_APPVER="1.0.0", wizard_install_mode="fresh"
        )
        storage_inode = self.storage.stat().st_ino
        for script in ("install_callback", "upgrade_callback"):
            with self.subTest(script=script):
                self.database.write_bytes(b"existing database")
                (self.storage / ".settings").write_text("hidden settings")
                nested = self.storage / "old" / ".nested"
                nested.mkdir(parents=True)
                (nested / "library-link").symlink_to(
                    self.library, target_is_directory=True
                )
                (nested / "etc-link").symlink_to(self.etc, target_is_directory=True)
                self.assert_success(self.invoke(script))
                self.assertFalse(self.database.exists())
                self.assertFalse((self.storage / ".settings").exists())
                self.assertFalse((self.storage / "old").exists())
                self.assertEqual(self.storage.stat().st_ino, storage_inode)
                for name in ("database", "covers", "indexes", "logs", "secrets"):
                    self.assertTrue((self.storage / name).is_dir(), name)
                self.assert_originals_preserved()

    def test_v1_fresh_install_also_resets_storage(self) -> None:
        self.environment["wizard_install_mode"] = "fresh"
        self.assert_success(self.invoke("upgrade_callback"))
        self.assertFalse(self.database.exists())
        self.assert_originals_preserved()

    def test_first_fresh_install_prepares_empty_storage(self) -> None:
        self.environment.pop("TRIM_OLD_APPVER")
        self.environment.update(
            wizard_install_mode="fresh",
            TRIM_PKGVAR=str(self.root / "first-install"),
            TEST_CONTAINER_STATES="",
        )
        Path(self.environment["TRIM_PKGVAR"]).mkdir()
        self.assert_success(self.invoke("install_init"))
        self.assert_success(self.invoke("install_callback"))
        self.assertTrue((self.root / "first-install/storage/database").is_dir())
        self.assert_originals_preserved()

    def test_fresh_callbacks_do_not_require_docker_access(self) -> None:
        self.environment.update(wizard_install_mode="fresh", TEST_DOCKER_EXIT="126")
        for script in ("install_callback", "upgrade_callback"):
            with self.subTest(script=script):
                self.database.write_bytes(b"existing database")
                self.assert_success(self.invoke(script))
                self.assertFalse(self.database.exists())
                self.assert_originals_preserved()
                self.assertFalse(self.docker_calls.exists())

    def test_invalid_mode_and_port_cannot_erase_storage(self) -> None:
        for mode, port in (("invalid", "3000"), ("", "3000"), ("fresh", "80")):
            self.environment.update(wizard_install_mode=mode, wizard_port=port)
            for script in ("install_callback", "upgrade_callback"):
                with self.subTest(mode=mode, port=port, script=script):
                    self.assertEqual(self.invoke(script).returncode, 1)
                    self.assert_storage_preserved()
        self.assertFalse(self.docker_calls.exists())

    def test_unsafe_data_roots_cannot_erase_storage(self) -> None:
        self.environment["wizard_install_mode"] = "fresh"
        for root in ("", "/", "relative", str(self.root / "missing")):
            with self.subTest(root=root):
                self.environment["TRIM_PKGVAR"] = root
                self.assertEqual(self.invoke("install_callback").returncode, 1)
                self.assertIn("data directory is invalid", self.log.read_text())
                self.assert_storage_preserved()

    def test_storage_symlink_is_rejected_but_fnos_var_symlink_is_supported(
        self,
    ) -> None:
        self.environment["wizard_install_mode"] = "fresh"
        linked_var = self.root / "linked-var"
        linked_var.symlink_to(self.package_var, target_is_directory=True)
        self.environment["TRIM_PKGVAR"] = str(linked_var)
        self.assert_success(self.invoke("install_callback"))
        alternate_var = self.root / "alternate-var"
        alternate_var.mkdir()
        (alternate_var / "storage").symlink_to(self.library, target_is_directory=True)
        self.environment["TRIM_PKGVAR"] = str(alternate_var)
        self.assertEqual(self.invoke("install_callback").returncode, 1)
        self.assert_originals_preserved()

    def test_removal_failure_stops_before_preparing_directories(self) -> None:
        self.environment["wizard_install_mode"] = "fresh"
        self.write_executable("find", "#!/bin/bash\nexit 1\n")
        self.assertEqual(self.invoke("install_callback").returncode, 1)
        self.assertIn("Could not erase", self.log.read_text())
        self.assertFalse((self.storage / "covers").exists())
        self.assert_storage_preserved()

    def test_settings_and_restarts_never_apply_saved_fresh_choice(self) -> None:
        self.environment.update(wizard_install_mode="fresh", TRIM_OLD_APPVER="0.9.0")
        for script, arguments in (
            ("config_init", ()),
            ("config_callback", ()),
            ("main", ("stop",)),
            ("main", ("start",)),
            ("main", ("stop",)),
            ("main", ("start",)),
        ):
            self.assert_success(self.invoke(script, *arguments))
            self.assert_storage_preserved()
        self.assertFalse(self.docker_calls.exists())

    def test_status_uses_shared_discovery_and_distinguishes_query_failure(self) -> None:
        self.environment["TEST_FOLDER_LABEL"] = self.folder_label(
            self.settings(self.library)
        )
        for states, docker_exit, expected in (
            ("running", "0", 0),
            ("exited\nrunning", "0", 0),
            ("exited", "0", 3),
            ("", "0", 3),
            ("", "1", 1),
        ):
            with self.subTest(states=states, docker_exit=docker_exit):
                self.environment.update(
                    TEST_CONTAINER_STATES=states, TEST_DOCKER_EXIT=docker_exit
                )
                self.assertEqual(self.invoke("main", "status").returncode, expected)
                self.assertFalse((self.root / "applied.yaml").exists())
                self.assert_storage_preserved()


if __name__ == "__main__":
    unittest.main()

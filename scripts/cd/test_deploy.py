"""Offline tests for the rollout state machine. No cloud connection required."""
import gzip
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import connect
import deploy
import manifest


def fixture(sha):
    return {"sha": sha, "images": {
        app: f"swr.example/course/campus-{app}@sha256:" + "a" * 64
        for app in manifest.APPS}, "schema": manifest.migrations()}


class DeploymentInputsTest(unittest.TestCase):
    def test_missing_inputs_report_names_only_before_ssh(self):
        with patch.dict(os.environ, {}, clear=True), patch.object(connect.subprocess, "run") as run:
            with self.assertRaisesRegex(ValueError, "Missing deployment secrets: .*ECS_HOST"):
                connect.main()
            os.environ.update(dict.fromkeys(connect.DEPLOY_SECRETS, "private-fixture"))
            os.environ["SSH_PRIVATE_KEY"] = "  "
            with self.assertRaises(ValueError) as err:
                connect.main()
            self.assertEqual(str(err.exception), "Missing deployment secrets: SSH_PRIVATE_KEY")
            run.assert_not_called()
            os.environ["SSH_PRIVATE_KEY"] = "private-fixture"
            connect.check_secrets()


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.base = Path(tmp.name) / "production"
        self.stage = self.base / "stage"
        for directory in [self.stage, self.base / "releases", self.base / "backups"]:
            directory.mkdir(parents=True)
        self.calls = []
        self.versions = []
        self.fail = None
        self.volume = False
        self.cfg = dict(settings={"WEB_PORT": "28080", "M2_MIGRATION_LINEAGE": "m2",
                                  "DEMO_PASSWORD": "fixture"},
                        registry="swr.example", namespace="course", operation="deploy",
                        username="fixture", password="fixture")
        self.a, self.b = "a" * 40, "b" * 40
        self.state = self.base / "current.json"
        self.enterContext(patch.object(deploy, "verify", self.verify))
        self.real_run = deploy.run
        self.enterContext(patch.object(deploy, "run", self.run_command))
        self.enterContext(patch("deploy.shutil.disk_usage", return_value=type("Disk", (), {"free": 2**34})))

    def verify(self, port, sha, password):
        self.versions.append(sha)
        if sha == self.fail:
            raise ValueError("bad web SHA")

    def run_command(self, *args, **kwargs):
        if args[0] == "gzip":
            return self.real_run(*args, **kwargs)
        self.calls.append(args)
        if args[1] == "volume":
            result = "campus-production_mysql-data" if self.volume else ""
            return subprocess.CompletedProcess(args, 0, stdout=result)
        if "exec" in args:
            kwargs["stdout"].write(b"-- Dump completed on test\n")
        if "up" in args:
            self.volume = True

    def apply(self, rev, extra=False, rollback=False):
        m = fixture(rev)
        if extra:
            m["schema"]["backend/m1/new.sql"] = "c" * 64
        (self.stage / "release.json").write_text(json.dumps(m))
        for name in ["compose.deploy.yml", "init.sh"]:
            (self.stage / name).touch()
        deploy.deploy(self.stage, dict(self.cfg, sha=rev, operation="rollback" if rollback else "deploy"))

    def test_promote_repeat_and_rollback(self):
        self.apply(self.a)
        self.apply(self.a)
        self.apply(self.b)
        self.apply(self.a, rollback=True)
        self.assertEqual(self.versions, [self.a, self.a, self.b, self.a])
        backups = list((self.base / "backups").glob("*.gz"))
        self.assertEqual(len(backups), 3)
        self.assertIn(b"Dump completed", gzip.decompress(backups[0].read_bytes()))
        self.assertFalse(any("down" in call for call in self.calls))

    def test_wrong_digest_and_registry_rejected(self):
        for image in ["swr.example/course/campus-web:latest", "other/website@sha256:" + "0"*64]:
            item = fixture(self.a)
            item["images"]["web"] = image
            with self.assertRaises(ValueError):
                manifest.validate(item, "swr.example", "course")

    def test_require_both_infrastructure_images_from_swr(self):
        for service in ("mysql", "mailpit"):
            release = fixture(self.a)
            del release["images"][service]
            with self.assertRaisesRegex(ValueError, "incomplete release"):
                manifest.validate(release, "swr.example", "course")
            release["images"][service] = f"docker.io/library/{service}@sha256:" + "a" * 64
            with self.assertRaisesRegex(ValueError, "invalid " + service):
                manifest.validate(release, "swr.example", "course")

    def test_missing_pulled_image_leaves_active_services_untouched(self):
        self.apply(self.a)
        self.calls.clear()
        def missing(*args, **kwargs):
            if args[:3] == ("docker", "image", "inspect") and "campus-mailpit@" in args[3]:
                raise subprocess.CalledProcessError(1, args)
            return self.run_command(*args, **kwargs)
        with patch.object(deploy, "run", missing), self.assertRaises(subprocess.CalledProcessError):
            self.apply(self.b)
        self.assertEqual(json.loads(self.state.read_text())["sha"], self.a)
        self.assertTrue(any("pull" in call for call in self.calls))
        self.assertFalse(any("stop" in call or "up" in call for call in self.calls))
        self.assertFalse((self.base / "needs-inspection").exists())

    def test_failed_probe_restores_known_good(self):
        self.apply(self.a)
        self.fail = self.b
        with self.assertRaisesRegex(ValueError, "bad web SHA"):
            self.apply(self.b)
        self.assertEqual(self.versions, [self.a, self.b, self.a])
        self.assertEqual(json.loads(self.state.read_text())["sha"], self.a)
        with self.assertRaisesRegex(ValueError, "not an accepted"):
            self.apply(self.b, rollback=True)

    def test_migration_failure_freezes_further_updates(self):
        self.apply(self.a)
        self.fail = self.b
        with self.assertRaisesRegex(ValueError, "bad web SHA"):
            self.apply(self.b, extra=True)
        self.assertEqual(self.versions, [self.a, self.b])
        with self.assertRaisesRegex(ValueError, "inspection"):
            self.apply(self.a)

    def test_database_downgrade_rejected_before_stop(self):
        self.apply(self.a)
        self.apply(self.b, extra=True)
        self.calls.clear()
        with self.assertRaisesRegex(ValueError, "migration"):
            self.apply(self.a, rollback=True)
        self.assertEqual(self.calls, [])

    def test_edited_migration_rejected(self):
        m = fixture(self.a)
        m["schema"][next(iter(m["schema"]))] = "0" * 64
        with self.assertRaisesRegex(ValueError, "migration"):
            manifest.compatible(fixture(self.a), m)

    def test_prevent_empty_replacement_database(self):
        self.apply(self.a)
        self.volume = False
        with self.assertRaisesRegex(ValueError, "missing volume"):
            self.apply(self.b)

    def test_backup_failure_restores_old_services(self):
        self.apply(self.a)
        with patch.object(deploy, "backup", side_effect=OSError("disk full")):
            with self.assertRaisesRegex(OSError, "disk full"):
                self.apply(self.b)
        self.assertEqual(self.versions, [self.a, self.a])
        self.assertFalse((self.base / "needs-inspection").exists())

    def test_no_implicit_lineage_switch(self):
        self.apply(self.a)
        self.cfg["settings"]["M2_MIGRATION_LINEAGE"] = "m1"
        with self.assertRaisesRegex(ValueError, "lineage"):
            self.apply(self.b)

    def test_truncated_dump_is_not_published(self):
        out = self.base / "test.sql.gz"
        with self.assertRaisesRegex(ValueError, "truncated"):
            deploy.backup(lambda *args, **kw: kw["stdout"].write(b"partial"), out)
        self.assertFalse(out.exists())

    def test_separate_ports_and_unique_secrets(self):
        env = dict(TARGET="production", OPERATION="rollback", RELEASE_SHA=self.a,
                   SWR_REGISTRY="swr.example", SWR_NAMESPACE="course",
                   SWR_PULL_USER="fixture", SWR_PULL_PASSWORD="fixture")
        for i, name in enumerate(["MYSQL_ROOT_PASSWORD", "M1_DB_PASSWORD", "M2_DB_PASSWORD",
                                  "M3_DB_PASSWORD", "SERVICE_KEY", "DEMO_PASSWORD"]):
            env[name] = str(i)*48
        with patch.dict(os.environ, env, clear=True):
            self.assertEqual(connect.config()["settings"]["WEB_PORT"], "28080")
            os.environ["DEMO_PASSWORD"] = env["SERVICE_KEY"]
            with self.assertRaisesRegex(ValueError, "distinct"):
                connect.config()


if __name__ == "__main__":
    unittest.main()

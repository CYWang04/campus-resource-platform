"""Run on ECS as root, in a per-run staging directory prepared by Ansible."""
import fcntl
import gzip
import json
import os
import re
import shutil
import subprocess
import tempfile
import time
from pathlib import Path

from manifest import SHA, compatible, require, validate
from probe import verify


def run(*args, **kwargs):
    return subprocess.run(args, check=True, timeout=1200, **kwargs)


def atomic_json(path, data):
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(data, sort_keys=True))
    os.replace(tmp, path)


def backup(compose, destination):
    # All app writers are stopped by the caller. Pipe failure must not be masked by gzip.
    tmp = destination.with_suffix(".partial")
    command = ['exec', '-T', 'mysql', 'sh', '-c',
               'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysqldump -uroot --single-transaction '
               '--quick --set-gtid-purged=OFF --no-tablespaces --databases campus_m1 campus_m2 campus_m3']
    try:
        with tmp.open("wb") as out:
            compose(*command, stdout=out)
        with tmp.open("rb") as raw, gzip.open(destination.with_suffix(".gz.tmp"), "wb") as gz:
            shutil.copyfileobj(raw, gz)
        packed = destination.with_suffix(".gz.tmp")
        run("gzip", "-t", str(packed))
        with tmp.open("rb") as raw:
            raw.seek(max(0, tmp.stat().st_size - 512))
            require(b"Dump completed" in raw.read(), "truncated database backup")
        packed.replace(destination)
    finally:
        tmp.unlink(missing_ok=True)
        destination.with_suffix(".gz.tmp").unlink(missing_ok=True)


def deploy(stage, cfg):
    base = stage.parent
    target = base.name
    require(target in ("production", "test"), "bad target")
    project = "campus-" + target
    state = base / "current.json"
    current = json.loads(state.read_text()) if state.exists() else None
    sha = cfg["sha"]
    require(re.fullmatch(SHA, sha), "invalid SHA")
    rollback = cfg["operation"] == "rollback"
    settings = cfg["settings"]
    dest = base / "releases" / sha

    def read(folder):
        manifest = json.loads((folder / "release.json").read_text())
        validate(manifest, cfg["registry"], cfg["namespace"])
        return manifest

    require(cfg["operation"] in ("deploy", "rollback"), "bad operation")
    hold = base / "needs-inspection"
    require(not hold.exists(), "failed migration or recovery needs DBA inspection")
    if rollback:
        require(current and (dest / "verified").exists(), "not an accepted release on this host")
        new = read(dest)
    else:
        new = read(stage)
    require(new["sha"] == sha, "manifest mismatch")
    if current:
        previous = base / "releases" / current["sha"]
        old = read(previous)
        compatible(old, new, rollback)
        require(current["lineage"] == settings["M2_MIGRATION_LINEAGE"], "M2 lineage changed")
        require(current["port"] == settings["WEB_PORT"], "port changed, schedule a maintenance window")
    volume = project + "_mysql-data"
    volumes = run("docker", "volume", "ls", "--format", "{{.Name}}",
                  capture_output=True, text=True).stdout.splitlines()
    require((volume in volumes) == bool(current), "untracked or missing volume, inspect before retry")

    if not rollback:
        if dest.exists():
            require(read(dest) == new, "SHA already bound to a different image set")
        else:
            bundle = stage / "bundle"
            (bundle / "mysql").mkdir(parents=True)
            for name in ("release.json", "compose.deploy.yml"):
                shutil.copyfile(stage / name, bundle / name)
            shutil.copyfile(stage / "init.sh", bundle / "mysql/init.sh")
            (bundle / "mysql/init.sh").chmod(0o644)
            bundle.rename(dest)

    def compose_for(path):
        images = read(path)["images"]
        env = dict(os.environ, **settings, **{app.upper() + "_IMAGE": img for app, img in images.items()})
        def compose(*args, **kwargs):
            return run("docker", "compose", "-p", project, "-f", str(path / "compose.deploy.yml"),
                       *args, env=env, **kwargs)
        return compose

    def start(compose, revision):
        # Recreate Nginx even when reverting to old images so DNS follows the new containers.
        compose("up", "-d", "--no-build", "--wait", "--wait-timeout", "600",
                "mysql", "mailpit", "m2", "m1", "m3")
        compose("up", "-d", "--no-build", "--no-deps", "--force-recreate", "web")
        verify(settings["WEB_PORT"], revision, settings["DEMO_PASSWORD"])

    dc = compose_for(dest)
    dc("config", "-q")
    run("docker", "login", cfg["registry"], "-u", cfg["username"], "--password-stdin",
        input=cfg["password"], text=True)
    dc("pull", "--policy", "always")
    for service, image in new["images"].items():
        run("docker", "image", "inspect", image, "--format", "{{.Id}}",
            stdout=subprocess.DEVNULL)
        print(f"Verified ECS pull {service} {image.split('@')[1]}", flush=True)
    require(shutil.disk_usage(base).free > 1024**3, "less than 1 GiB free after pull")
    prev = compose_for(previous) if current else None
    changing = False
    hold.write_text(sha)
    try:
        if current:
            prev("stop", "web", "m1", "m3", "m2")
            backup(prev, base / "backups" / f"{time.time_ns()}-{current['sha']}.sql.gz")
        changing = True
        start(dc, sha)
        atomic_json(state, {"sha": sha, "lineage": settings["M2_MIGRATION_LINEAGE"],
                            "port": settings["WEB_PORT"], "time": int(time.time())})
    except Exception:
        if current and (not changing or old["schema"] == new["schema"]):
            print("Restoring previous application set", flush=True)
            start(prev, current["sha"])
            hold.unlink(missing_ok=True)
        else:
            print("No compatible automatic rollback. Preserving database for inspection.", flush=True)
            dc("stop", "web", "m1", "m3", "m2")
        raise
    (dest / "verified").touch()
    hold.unlink()
    print(f"{target} {cfg['operation']} {sha} OK")


def main():
    os.umask(0o077)
    stage = Path(__file__).resolve().parent
    file = stage / "input.json"
    cfg = json.loads(file.read_text())
    file.unlink()
    with (stage.parent / "deploy.lock").open("a") as lock, tempfile.TemporaryDirectory(dir=stage) as tmp:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        os.environ["DOCKER_CONFIG"] = tmp
        deploy(stage, cfg)


if __name__ == "__main__":
    main()

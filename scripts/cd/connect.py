"""Prepare runner-local SSH config. Secrets never appear in command arguments."""
import json
import os
import re
import subprocess
import tempfile
from pathlib import Path

from manifest import SHA, require, validate, migrations

env = os.environ


def config():
    target = env["TARGET"]
    require(target in ("test", "production"), "invalid target")
    action = env["OPERATION"]
    require(action in ("deploy", "rollback"), "unknown operation")
    require(action == "deploy" or target == "production", "invalid rollback")
    sha = env["RELEASE_SHA"]
    require(re.fullmatch(SHA, sha), "expected 40 lowercase hex characters")
    registry, namespace = env["SWR_REGISTRY"], env["SWR_NAMESPACE"]
    if action == "deploy":
        release = json.loads(Path("release.json").read_text())
        validate(release, registry, namespace)
        require(sha == release["sha"], "wrong manifest")
        if target == "test":
            require(migrations() == release["schema"], "unexpected migration tree")
    settings = {}
    for key in ("MYSQL_ROOT_PASSWORD", "M1_DB_PASSWORD", "M2_DB_PASSWORD",
                "M3_DB_PASSWORD", "SERVICE_KEY", "DEMO_PASSWORD"):
        value = env[key]
        require(re.fullmatch(r"[A-Fa-f0-9]{32,64}", value), f"{key} must be 32-64 hex characters")
        settings[key] = value
    require(len(set(settings.values())) == len(settings), "use distinct secrets")
    settings["M2_MIGRATION_LINEAGE"] = env.get("M2_MIGRATION_LINEAGE") or "m2"
    require(settings["M2_MIGRATION_LINEAGE"] in ("m1", "m2"), "bad M2 lineage")
    settings["WEB_PORT"] = env.get("WEB_PORT") or ("18080" if target == "test" else "28080")
    require(settings["WEB_PORT"].isdigit() and 1024 <= int(settings["WEB_PORT"]) <= 65535,
            "bad port")
    settings["WEB_BIND"] = env.get("WEB_BIND") or "127.0.0.1"
    require(settings["WEB_BIND"] in ("127.0.0.1", "0.0.0.0"), "bad bind address")
    require(env["SWR_PULL_USER"] and env["SWR_PULL_PASSWORD"], "missing SWR pull credentials")
    return dict(settings=settings, registry=registry, namespace=namespace, operation=action,
                sha=sha, username=env["SWR_PULL_USER"], password=env["SWR_PULL_PASSWORD"])


DEPLOY_SECRETS = (
    "SWR_PULL_USER", "SWR_PULL_PASSWORD", "ECS_HOST", "ECS_USER",
    "SSH_PRIVATE_KEY", "SSH_KNOWN_HOSTS", "MYSQL_ROOT_PASSWORD",
    "M1_DB_PASSWORD", "M2_DB_PASSWORD", "M3_DB_PASSWORD", "SERVICE_KEY", "DEMO_PASSWORD",
)


def check_secrets():
    missing = [key for key in DEPLOY_SECRETS if not env.get(key, "").strip()]
    require(not missing, "Missing deployment secrets: " + ", ".join(missing))


def main():
    check_secrets()
    os.umask(0o077)
    host, user = env["ECS_HOST"], env["ECS_USER"]
    require(re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9.-]*", host), "bad ECS host")
    require(re.fullmatch(r"[a-z_][a-z0-9_-]*", user), "bad SSH user")
    require(env["SSH_KNOWN_HOSTS"].strip() and env["SSH_PRIVATE_KEY"].strip(), "missing SSH inputs")
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        (root / "key").write_text(env["SSH_PRIVATE_KEY"].strip() + "\n")
        (root / "known").write_text(env["SSH_KNOWN_HOSTS"].strip() + "\n")
        (root / "input").write_text(json.dumps(config()))
        inventory = {"all": {"hosts": {"ecs": {
            "ansible_host": host, "ansible_user": user,
            "ansible_python_interpreter": "/usr/bin/python3",
            "ansible_ssh_private_key_file": str(root / "key"),
            "ansible_ssh_common_args": "-o IdentitiesOnly=yes -o StrictHostKeyChecking=yes "
                                       f"-o UserKnownHostsFile={root}/known"}}}}
        (root / "hosts.yml").write_text(json.dumps(inventory))
        child = {k: env[k] for k in ("PATH", "HOME", "TARGET", "OPERATION",
                                     "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT")}
        child.update(INPUT_FILE=str(root / "input"), LANG="C.UTF-8", ANSIBLE_HOST_KEY_CHECKING="True")
        subprocess.run(["ansible-playbook", "-i", str(root / "hosts.yml"),
                        "infra/ansible/deploy.yml"], check=True, env=child)


if __name__ == "__main__":
    main()

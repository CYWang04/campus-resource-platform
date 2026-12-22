"""Release metadata contains no credentials. Validate again on ECS before pulling."""
import hashlib
import json
import re
import sys
from pathlib import Path

BACKENDS = ("m1", "m2", "m3")
APPS = (*BACKENDS, "web", "mysql", "mailpit")
SHA = r"[0-9a-f]{40}"
DIGEST = r"[0-9a-f]{64}"


def require(condition, why):
    if not condition:
        raise ValueError(why)


def migrations():
    files = {}
    for app in BACKENDS:
        for path in Path("backend", app, "src/main").rglob("V*__*"):
            if "/db/migration/" in str(path) and path.suffix in {".sql", ".java"}:
                files[str(path)] = hashlib.sha256(path.read_bytes()).hexdigest()
    return dict(sorted(files.items()))


def validate(m, registry, namespace):
    require(re.fullmatch(SHA, m["sha"]), "invalid commit")
    require(re.fullmatch(r"[a-z0-9.-]+(:[0-9]+)?", registry) and
            re.fullmatch(r"[a-z0-9][a-z0-9_.-]*", namespace), "invalid SWR location")
    require(set(m["images"]) == set(APPS), "incomplete release")
    for app in APPS:
        prefix = f"{registry}/{namespace}/campus-{app}@sha256:"
        image = m["images"][app]
        require(image.startswith(prefix) and re.fullmatch(DIGEST, image[len(prefix):]),
                f"invalid {app} digest or repository")
    for app in BACKENDS:
        require(any(p.startswith(f"backend/{app}/") for p in m["schema"]), "missing migrations")
    require(all(re.fullmatch(DIGEST, v) for v in m["schema"].values()), "bad schema hash")


def compatible(old, new, rollback=False):
    # Reject even Java migration edits, which Flyway may not checksum by default.
    require(old["schema"].items() <= new["schema"].items(), "migration changed or removed")
    if rollback:
        require(old["schema"] == new["schema"], "rollback crosses schema boundary")


if __name__ == "__main__":
    sha, registry, namespace, *images = sys.argv[1:]
    release = dict(sha=sha, images=dict(zip(APPS, images, strict=True)), schema=migrations())
    validate(release, registry, namespace)
    print(json.dumps(release, indent=2, sort_keys=True))

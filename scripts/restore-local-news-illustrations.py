"""Restore the November 30 local SVGs, preserving later unrelated image changes."""

import argparse
import hashlib
import json
from pathlib import Path
import subprocess

CONTAINER = "sebu-v2-local-mysql-1"
MYSQL = [
    "docker", "--context", "desktop-linux", "exec", "-i", CONTAINER, "sh", "-c",
    'export MYSQL_PWD="$MYSQL_PASSWORD"; exec mysql --default-character-set=utf8mb4 '
    '--batch --raw --skip-column-names -u "$MYSQL_USER" "$MYSQL_DATABASE"',
]


def query(sql):
    result = subprocess.run(MYSQL, input=sql, text=True, encoding="utf-8", capture_output=True, check=True)
    return [line.split("\t") for line in result.stdout.splitlines()]


def checksum(svg):
    return hashlib.sha256(svg.encode("utf-8")).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apply", action="store_true", help="Apply the six-image recovery after checking old hashes")
    args = parser.parse_args()
    source = json.loads(Path(__file__).with_name("news-illustrations-20261130.json").read_text(encoding="utf-8"))
    if {item["id"] for item in source} != {2, 6, 7, 8, 9, 10} or len(source) != 6:
        raise RuntimeError("Unexpected article set.")
    if query("SELECT DATABASE();") != [["sebu_ai_local"]]:
        raise RuntimeError("Expected the isolated sebu_ai_local database.")
    inspect = subprocess.run(["docker", "--context", "desktop-linux", "inspect", CONTAINER],
                             text=True, encoding="utf-8", capture_output=True, check=True)
    binding = json.loads(inspect.stdout)[0]["HostConfig"]["PortBindings"]["3306/tcp"]
    if binding != [{"HostIp": "127.0.0.1", "HostPort": "13306"}]:
        raise RuntimeError("Expected local MySQL on loopback port 13306.")
    rows = query("SELECT id,original_title,SHA2(illustration_svg,256) FROM news_article "
                 "WHERE id IN(2,6,7,8,9,10) AND status='READY' AND preview=FALSE AND attempt_token IS NULL;")
    current = {int(key): (title, digest) for key, title, digest in rows}
    if len(current) != 6:
        raise RuntimeError("All six articles must exist and have no active regeneration.")
    changes = []
    for item in source:
        title, digest = current[item["id"]]
        desired = checksum(item["svg"])
        if title != item["title"] or digest not in {item["replacesSha256"], desired}:
            raise RuntimeError(f"Article {item['id']} was changed independently. Recovery stopped.")
        if digest != desired:
            changes.append(item)
    if args.apply and changes:
        values = " ".join(f"WHEN {item['id']} THEN 0x{item['svg'].encode('utf-8').hex()}" for item in changes)
        hashes = " ".join(f"WHEN {item['id']} THEN '{item['replacesSha256']}'" for item in changes)
        ids = ",".join(str(item["id"]) for item in changes)
        query("START TRANSACTION; UPDATE news_article SET illustration_svg=CASE id " + values +
              " END,updated_at=UTC_TIMESTAMP() WHERE id IN(" + ids +
              ") AND status='READY' AND preview=FALSE AND attempt_token IS NULL "
              "AND SHA2(illustration_svg,256)=CASE id " + hashes + " END; COMMIT;")
        rows = query("SELECT id,SHA2(illustration_svg,256) FROM news_article WHERE id IN(2,6,7,8,9,10);")
        actual = {int(key): digest for key, digest in rows}
        if any(actual.get(item["id"]) != checksum(item["svg"]) for item in source):
            raise RuntimeError("An image changed during recovery. Recheck the six image versions.")
    print(json.dumps({"applied": args.apply, "pendingBeforeRun": len(changes), "articles": len(source)}))


if __name__ == "__main__":
    main()

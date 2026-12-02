"""Announce a deployed production release using its published Korean notes."""

import json
import os
import re
import subprocess
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen


def section_items(body, heading):
    lines = []
    active = False
    for line in body.splitlines():
        line = line.strip()
        if line.startswith("#"):
            active = line == f"## {heading}"
        elif active and line.startswith(("- ", "* ")):
            lines.append(line[2:].strip())
    return lines


SOURCE = r"(?:#\d+|[0-9a-f]{40})"
ATTRIBUTION = re.compile(rf"^({SOURCE}(?:\s*,\s*{SOURCE})*)\s+(?:에서\s+)?")


def short_change(text):
    text = re.sub(r"^\[[^\]]+\]\s*", "", text).rstrip(". ")
    # Preserve the action at the end of Korean release sentences.
    text = re.sub(r"(\S+)할 수 있도록 (?:하였습니다|했습니다)$", r"\1 기능 구현", text)
    text = re.sub(r"(구현|추가|수정|변경|개선|제거|적용)(?:하였습니다|했습니다)$", r"\1", text)
    text = re.sub(r"([가-힣]+)[을를] (구현|추가|수정|변경|개선|제거|적용)$", r"\1 \2", text)
    if len(text) > 55:
        # Keep both the subject and outcome without joining unrelated words.
        start = text[:24].rsplit(" ", 1)[0]
        end = text[-26:].split(" ", 1)[-1]
        text = f"{start} … {end}"
    return text + "."


def description(items, repo_url):
    groups = {}
    for index, item in enumerate(items):
        attribution = ATTRIBUTION.match(item)
        sources = re.findall(SOURCE, attribution[1]) if attribution else [index]
        change = item[attribution.end():] if attribution else item
        for source in sources:
            groups.setdefault(source, {})[change] = None

    lines = []
    for source, changes in list(groups.items())[:5]:
        line = "• " + short_change(", ".join(change.rstrip(". ") for change in changes))
        if isinstance(source, str):
            if source.startswith("#"):
                line += f" [PR{source}]({repo_url}/pull/{source[1:]})"
            else:
                line += f" [{source[:7]}]({repo_url}/commit/{source})"
        lines.append(line)
    if len(groups) > len(lines):
        lines.append(f"외 {len(groups) - len(lines)}건은 전체 릴리스 노트에서 확인하세요.")
    return "\n".join(lines)


def api(path, *args):
    result = subprocess.check_output(
        ["gh", "api", f"repos/{os.environ['GITHUB_REPOSITORY']}/{path}", *args],
        encoding="utf-8",
    )
    return json.loads(result)


def pages(path):
    return (row for page in api(path, "--paginate", "--slurp") for row in page)


def record_delivery(deployment_id, description):
    api(f"deployments/{deployment_id}/statuses", "-f", "state=success",
        "-f", f"description={description}", "-F", "auto_inactive=false",
        "-f", f"log_url={os.environ['GITHUB_SERVER_URL']}/{os.environ['GITHUB_REPOSITORY']}"
              f"/actions/runs/{os.environ['GITHUB_RUN_ID']}")


def main():
    tag = os.environ["RELEASE_TAG"]
    source = os.environ["SOURCE_SHA"]
    if api(f"commits/{tag}")["sha"] != source:
        print("Deployment reused a previous release version.")
        return

    release = api(f"releases/tags/{tag}")
    items = section_items(release["body"] or "", "수정내역")
    for pr in pages(f"commits/{source}/pulls"):
        if (pr["merge_commit_sha"] == source and pr["merged_at"] and
                pr["base"]["ref"] == "main" and
                any(label["name"] == "release:릴리즈" for label in pr["labels"])):
            body = pr["body"] or ""
            items = section_items(body, "배포 요약") or items or section_items(body, "본문")
            break

    deployment_id = os.environ["DEPLOYMENT_ID"]
    sha = api(f"deployments/{deployment_id}")["sha"]
    marker = f"Discord release announcement sent for {tag}"
    channel = os.environ["DISCORD_CHANNEL"]
    # The original marker records delivery to desktop.
    if channel != "desktop":
        marker += f" ({channel})"
    pending = f"Discord delivery unconfirmed for {tag} ({channel})"
    retry = f"Discord retry approved for {tag} ({channel})"
    for deployment in pages(f"deployments?sha={sha}&environment=production"):
        path = f"deployments/{deployment['id']}/statuses"
        # GitHub returns newest first. An operator decision supersedes that attempt.
        latest = next((s["description"] for s in pages(path)
                       if s["description"] in (marker, pending, retry)), None)
        if latest == marker:
            print(f"Already announced {tag} to {channel}.")
            return
        if latest == pending:
            command = (f"gh api repos/{os.environ['GITHUB_REPOSITORY']}/{path} "
                       "-f state=success -F auto_inactive=false -f description=")
            raise SystemExit(f"Check {channel} for {tag} before rerunning.\n"
                             f"If received: {command}'{marker}'\n"
                             f"If missing: {command}'{retry}'")

    webhook = os.environ.get("DISCORD_WEBHOOK_URL")
    if not webhook:
        raise SystemExit(f"Configure the release webhook secret for {channel}.")
    payload = {
        "username": "cowork 배포 알림",
        "avatar_url": "https://avatars.githubusercontent.com/u/275500619?v=4",
        "allowed_mentions": {"parse": []},
        "embeds": [{
            "title": f"cowork 운영 배포 완료 · {tag}",
            "description": description(items, release["html_url"].split("/releases/")[0])
                           or "배포 변경 사항은 전체 릴리스 노트에서 확인하세요.",
            "url": release["html_url"],
            "color": 0x4CAF50,
        }],
    }
    webhook += ("&" if "?" in webhook else "?") + "wait=true"
    request = Request(webhook, data=json.dumps(payload).encode(),
                      headers={"Content-Type": "application/json", "User-Agent": "cowork-release"})
    record_delivery(deployment_id, pending)
    try:
        with urlopen(request, timeout=20):
            pass
    except HTTPError as error:
        raise SystemExit(f"Discord returned HTTP {error.code}.") from None
    except URLError:
        raise SystemExit("Cannot reach the Discord release webhook.") from None
    record_delivery(deployment_id, marker)


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Offline checks. Diagnostics contain only a relative location and a rule ID."""

import argparse
import os
from pathlib import Path
import re
import subprocess
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[1]
REQUIRED = ("LICENSE", "SECURITY.md", "THIRD_PARTY_NOTICES.md")
NOREPLY = re.compile(r"(?:\d+\+)?[\w-]+@users\.noreply\.github\.com", re.I)
TRAILER = re.compile(r"^\s*Co-Authored-By\s*:", re.I)
SDK = re.compile(r"com[./]pico[./]spatial", re.I)
PRIVATE_FILE = re.compile(
    r"(?i)(?:^|/)(?:\.android-sdk|local\.properties|keystore\.properties|\.env(?!\.example$).*"
    r"|.*\.(?:jks|keystore|pem|p12|key|token|secret))$"
)
RULES = {
    "PII-PATH": r"/(?:home|Users|root)/[\w.-]+|[a-z]:[\\/]+Users[\\/]+[^\\/\s]+",
    "PII-EMAIL": r"\b[\w.%+-]+@(?!example\.(?:org|com|net|test|invalid)\b)[\w.-]+\.[a-z]{2,}\b",
    "PII-IP": (r"(?<![\d.])(?:10\.\d{1,3}|172\.(?:1[6-9]|2\d|3[01])|192\.168|169\.254"
               r"|100\.(?:6[4-9]|[7-9]\d|1[01]\d|12[0-7]))(?:\.\d{1,3}){2}(?![\d.])"
               r"|\b(?:f[cd][\da-f]{2}|fe[89ab][\da-f]):(?:[\da-f]{0,4}:){2,}"),
    "PII-HOST": (r"\b(?:[\w-]+\.)+(?:internal|intranet|corp)\b"
                 r"|\b(?:byte(?:dance|d|oversea)|volc(?:engine|es))\b"
                 r"|\b(?:larkoffice|feishu|toutiao)\.[a-z]{2,}\b"),
    "PII-LAN": r"\b(?:[\w-]+\.)+(?:lan|local)\b",
    "PII-PHONE": r"(?<!\d)1[3-9]\d{9}(?!\d)",
    "PII-DEVICE": (r"\b(?:[0-9a-f]{2}:){5}[0-9a-f]{2}\b"
                   r"""|\b(?:adb\s+-s\s+|(?:serial|device_id|android_id)["']?\s*[:=]\s*)["']?[\w:-]{8,}"""),
    "KEY-PEM": r"-----BEGIN (?:RSA |EC |ENCRYPTED |DSA |OPENSSH |PGP )?PRIVATE KEY-----",
    "KEY-TOKEN": (r"\b(?:AKIA[A-Z0-9]{16}|gh[pousr]_[\w-]{30,}|github_pat_[\w-]{30,}"
                  r"|sk-[\w-]{20,}|Bearer\s+[\w.~+/-]{16,}|eyJ[\w-]+\.[\w-]+\.[\w-]{10,})\b"),
    "KEY-URL": (r"""\b[a-z][\w+.-]*://[^/\s@"':]+(?::[^/\s@"']+@"""
                r"|@(?!(?:example\.(?:org|com|net|test|invalid)|localhost)\b))"),
    "KEY-VALUE": (r"""\b(?:[\w-]+[_-])?(?:api[_-]?key|access[_-]?key|password|passwd|secret|token)"""
                  r"""["']?\s*[:=]\s*(?:["'][\w.~+/=-]{8,}["']|[\w.~+/-]{16,}=*\s*$)"""),
}
PATTERNS = {name: re.compile(rule, re.I) for name, rule in RULES.items()}

findings: set[tuple[str, int, str]] = set()
denied: list[str] = []


def git(*args, data=None):
    return subprocess.check_output(["git", *args], cwd=ROOT, input=data, stderr=subprocess.PIPE)


def files(*args):
    return filter(None, git(*args, "-z").decode().split("\0"))


def check_webp(path, data):
    if (data[:4] != b"RIFF" or data[8:12] != b"WEBP"
            or int.from_bytes(data[4:8], "little") + 8 != len(data)):
        report(path, 0, "WEBP-FORMAT")
        return
    pos = 12
    while pos + 8 <= len(data):
        if data[pos:pos + 4] in (b"EXIF", b"XMP ", b"ICCP"):
            report(path, 0, "WEBP-METADATA")
        size = int.from_bytes(data[pos + 4:pos + 8], "little")
        pos += 8 + size + (size & 1)
    if pos != len(data):
        report(path, 0, "WEBP-FORMAT")


def scan(path, data, *, historical=False):
    if any(p.search(path) for p in PATTERNS.values()) or any(w in path.casefold() for w in denied):
        report(".git/index", 0, "PRIVATE-NAME")
        path = ".git/index"
    elif PRIVATE_FILE.search(path):
        report(path, 0, "PRIVATE-FILE")
    if path.lower().endswith(".webp"):
        check_webp(path, data)
        return
    if data.startswith((b"\xff\xfe", b"\xfe\xff")):
        text = data.decode("utf-16")
    elif b"\0" in data:
        return
    else:
        text = data.decode("utf-8", "replace")
    shared = path.startswith("app/src/") and "spatial" not in path.split("/")[2].lower()
    for number, line in enumerate(text.splitlines(), 1):
        if denied and any(w in line.casefold() for w in denied):
            report(path, number, "PRIVATE-TERM")
        lan_text = line
        if path.endswith((".kt", ".kts")):
            # .local is a Kotlin property and .lan can be a package suffix.
            lan_text = " ".join(re.findall(r'"[^"]*"|//.*|/\*.*', line))
        if path.endswith((".kt", ".kts")) or line.lstrip().startswith("#"):
            line = re.sub(r'(?<!["\x27])\b(?:this|return|super|break|continue)@[A-Za-z_]\w*', "", line)
        for rule, pattern in PATTERNS.items():
            if pattern.search(lan_text if rule == "PII-LAN" else line):
                report(path, number, rule)
        if shared and SDK.search(line):
            report(path, number, "COMPAT-SDK")
        if path == "app/build.gradle" and SDK.search(line) and not line.strip().startswith("spatialImplementation "):
            report(path, number, "SDK-SCOPE")
        if path == "settings.gradle" and re.search(r"https?://", line):
            report(path, number, "FIXED-REPOSITORY")
    if not historical and path == "app/build.gradle":
        required = ("/META-INF/LICENSE*", "/META-INF/NOTICE*", "/META-INF/AL2.0", "/META-INF/LGPL2.1")
        merged = re.search(r"merges\s*\+=\s*\[([^]]*)]", text)
        excluded = re.search(r"excludes\s*\+?=\s*\[[^]]*(?:LICENSE|NOTICE|AL2\.0|LGPL2\.1)", text)
        if (not merged or not all(item in merged[1] for item in required)
                or "excludes.removeAll" not in text or excluded):
            report(path, 0, "LICENSE-PACKAGING")


def worktree():
    for name in files("ls-files", "--cached", "--others", "--exclude-standard"):
        file = ROOT / name
        if file.is_symlink():
            scan(name, os.fsencode(os.readlink(file)))
        elif file.is_file():
            scan(name, file.read_bytes())
    # A partially staged edit can hide a secret from a worktree-only scan.
    for name in files("diff", "--cached", "--name-only", "--diff-filter=ACMRT"):
        scan(name, git("show", ":" + name))
    for name in REQUIRED:
        file = ROOT / name
        if file.is_symlink() or not file.is_file() or not file.read_bytes().strip():
            report(name, 0, "MISSING")
        elif name == "LICENSE" and (b"MIT License" not in file.read_bytes() or b"Permission is hereby granted, free of charge" not in file.read_bytes()):
            report(name, 0, "LICENSE")
    notices = ROOT / "THIRD_PARTY_NOTICES.md"
    if notices.is_file() and not notices.is_symlink():
        contents = notices.read_text(encoding="utf-8")
        for name in ("build.gradle", "app/build.gradle"):
            for n, line in enumerate((ROOT / name).read_text(encoding="utf-8").splitlines(), 1):
                for dep in re.findall(r"""['"]([\w.-]+:[\w.-]+(?::[\w.-]+)?)['"]""", line):
                    if dep not in contents:
                        report(name, n, "MISSING-NOTICE")


def history(release):
    refs = git("for-each-ref", "--format=%(refname)").splitlines()
    main = b"refs/heads/main"
    if any(ref != main for ref in refs):
        report(".git/refs", 0, "INFO-NON-MAIN-REFS")
    # Existing main history is advisory during development. Gate the entire
    # candidate ancestry in --release mode, including files deleted later.
    baseline = set(git("rev-list", "main").splitlines()) if main in refs and not release else set()
    revisions = ["HEAD", "main"] if baseline else ["HEAD"]
    records = git("log", "-z", "--format=%H%x00%an%x00%ae%x00%cn%x00%ce%x00%B", *revisions, "--")
    fields = records.decode("utf-8", "replace").split("\0")
    for index in range(0, len(fields) - 1, 6):
        oid, author, email, committer, contact, message = fields[index:index + 6]
        prior = oid.encode() in baseline
        prefix = "INFO-" if prior else ""
        location = ".git/history"
        number = index // 6 + 1
        if not all(name == "Lethewind" and NOREPLY.fullmatch(addr)
                   for name, addr in [(author, email), (committer, contact)]):
            report(location, number, prefix + "GIT-IDENTITY")
        if any(TRAILER.match(line) for line in message.splitlines()):
            report(location, number, prefix + "CO-AUTHORED-BY")
        if not prior:
            scan(f"{location}/{number}", message.encode(), historical=True)
    history_files("main..HEAD" if baseline else "HEAD")


def history_files(rev):
    objects = git("rev-list", "--objects", rev, "--").splitlines()
    names = dict(row.split(b" ", 1) for row in objects if b" " in row)
    if not names:
        return
    types = git("cat-file", "--batch-check=%(objectname) %(objecttype)", data=b"\n".join(names) + b"\n")
    for entry in types.splitlines():
        oid, kind = entry.split()
        if kind == b"missing":
            raise ValueError
        if kind == b"blob":
            scan(names[oid].decode(), git("cat-file", "blob", oid.decode()), historical=True)


def check_apk(path):
    with zipfile.ZipFile(path) as apk:
        dex = [n for n in apk.namelist() if n.endswith(".dex")]
        if not dex:
            report("app/build", 0, "APK-NO-DEX")
        for name in [*dex, "AndroidManifest.xml"]:
            data = apk.read(name)
            if re.search(rb"com[./]pico[./]spatial", data.replace(b"\0", b""), re.I):
                report("app/build", 0, "APK-COMPAT-SDK")


def report(path, number, rule):
    if not re.fullmatch(r"[\w./ -]+", path) or path.startswith("/"):
        path = ".git/index"
    findings.add((path, number, rule))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--release", action="store_true", help="gate the entire HEAD history")
    parser.add_argument("--compat-apk", type=Path, help="check a built compat3d APK")
    parser.add_argument("--denylist", type=Path, help="external file of private terms, one per line")
    args = parser.parse_args()
    try:
        if args.denylist:
            if args.denylist.resolve().is_relative_to(ROOT):
                raise ValueError
            denied.extend(w.casefold() for w in args.denylist.read_text().splitlines() if w)
        worktree()
        history(args.release)
        if args.compat_apk:
            check_apk(args.compat_apk)
    except (OSError, ValueError, KeyError, RuntimeError, subprocess.CalledProcessError, zipfile.BadZipFile):
        print(".git:0:INCOMPLETE", file=sys.stderr)
        return 2
    for path, number, rule in sorted(findings):
        print(f"{path}:{number}:{rule}")
    return int(any(not rule.startswith("INFO-") for _, _, rule in findings))


if __name__ == "__main__":
    sys.exit(main())

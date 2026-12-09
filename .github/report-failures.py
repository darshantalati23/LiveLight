"""Turns failed tests into GitHub annotations, which anyone can read on the run's page.

Usage: python3 .github/report-failures.py server/target
"""
import glob
import os
import sys
import xml.etree.ElementTree as ET

target = sys.argv[1]


def annotate(level, title, lines):
    text = "%0A".join(line.replace("%", "%25").replace("\r", "") for line in lines)
    print(f"::{level} title={title}::{text}")


noise = ("at org.junit", "at java.", "at jdk.", "at org.apache", "at org.springframework.test", "at org.assertj")
for report in sorted(glob.glob(os.path.join(target, "surefire-reports", "TEST-*.xml"))):
    for case in ET.parse(report).getroot().iter("testcase"):
        for bad in case.findall("failure") + case.findall("error"):
            text = (bad.get("message") or "") + "\n" + (bad.text or "")
            lines = [line for line in text.splitlines() if line.strip() and not line.strip().startswith(noise)]
            annotate("error", case.get("classname").split(".")[-1] + "." + case.get("name"), lines[:30])

# Each replica ClusterTest started, with its last warnings.
for log in sorted(glob.glob(os.path.join(target, "cluster", "*.log"))):
    with open(log, encoding="utf-8", errors="replace") as f:
        warnings = [line[:300] for line in f if " WARN " in line or " ERROR " in line]
    if warnings:
        annotate("notice", "replica " + os.path.basename(log), warnings[-15:])

# Thread dumps taken by the watchdog, if a hang was suspected.
for dump in sorted(glob.glob(os.path.join(target, "hang", "*.txt"))):
    with open(dump, encoding="utf-8", errors="replace") as f:
        lines = f.read().splitlines()
    main = next((i for i, line in enumerate(lines) if line.startswith('"main"')), None)
    if main is not None:
        annotate("warning", "threads " + os.path.basename(dump), lines[main:main + 40])

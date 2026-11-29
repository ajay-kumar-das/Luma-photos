#!/usr/bin/env python3
"""Verify the backup and transfer policy in the packaged Android binary XML."""
import argparse
import re
import subprocess

DOMAINS = {
    "root", "file", "database", "sharedpref", "external",
    "device_root", "device_file", "device_database", "device_sharedpref",
}


def verify_rules(tree):
    # aapt renders the binary XML as an indented sequence of elements and attributes.
    expected = ["E: data-extraction-rules"]
    actual = [line for line in tree.splitlines() if "N: " not in line]
    elements = [line.strip().split(" (line=")[0] for line in actual if line.lstrip().startswith("E: ")]
    if elements != expected + sum(
        [[f"E: {section}"] + ["E: exclude"] * len(DOMAINS)
         for section in ("cloud-backup", "device-transfer")],
        [],
    ):
        raise ValueError("Unexpected packaged backup rules")

    sections = re.split(r"^  E: (?:cloud-backup|device-transfer)\b.*\n", tree, flags=re.M)
    if len(sections) != 3:
        raise ValueError("Missing backup or device transfer section")
    for section in sections[1:]:
        exclusions = re.split(r"^    E: exclude\b.*\n", section, flags=re.M)[1:]
        domains = []
        for exclusion in exclusions:
            domain = re.search(r'^      A: domain="([^"]+)"', exclusion, re.M)
            if domain is None or not re.search(r'^      A: path="\."(?: |$)', exclusion, re.M):
                raise ValueError("Backup exclusion does not cover the entire domain")
            domains.append(domain[1])
        if len(domains) != len(DOMAINS) or set(domains) != DOMAINS:
            raise ValueError("Backup exclusion domain is missing or duplicated")


def verify_package(aapt, apk):
    def dump(*args):
        return subprocess.check_output([aapt, "dump", *args], text=True)

    manifest = dump("xmltree", apk, "AndroidManifest.xml")
    for flag in ("allowBackup", "fullBackupContent"):
        boolean_false = rf"^\s*A: android:{flag}\(0x[0-9a-f]+\)=\(type 0x12\)0x0$"
        if not re.search(boolean_false, manifest, re.M):
            raise ValueError(f"{flag} must be false")
    reference = re.search(r"android:dataExtractionRules\(0x[0-9a-f]+\)=@(0x[0-9a-f]+)", manifest)
    if not reference:
        raise ValueError("Missing data extraction policy")
    resources = dump("--values", "resources", apk)
    filename = re.search(
        rf'^\s*resource {reference[1]} \S+:xml/\S+[^\n]*\n\s*\(string8\) "(res/[^"]+\.xml)"',
        resources,
        re.M,
    )
    if not filename:
        raise ValueError("Unable to locate packaged data extraction policy")
    verify_rules(dump("xmltree", apk, filename[1]))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("aapt")
    parser.add_argument("apk")
    args = parser.parse_args()
    try:
        verify_package(args.aapt, args.apk)
    except (ValueError, subprocess.CalledProcessError) as problem:
        parser.exit(1, f"{args.apk}: {problem}\n")

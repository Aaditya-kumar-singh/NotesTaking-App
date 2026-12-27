#!/usr/bin/env python3
"""Analyze APK size by category and enforce optional size budgets.

Zero external dependencies. Works locally and in GitHub Actions ($GITHUB_STEP_SUMMARY).
"""
from __future__ import annotations

import argparse
import os
import sys
import zipfile
from collections import defaultdict
from pathlib import Path


def format_mb(num_bytes: int) -> str:
    return f"{num_bytes / (1024 * 1024):.2f} MB"


def categorize(entry_name: str) -> str:
    if entry_name.endswith(".dex"):
        return "DEX (Kotlin/Java)"
    if entry_name.startswith("lib/") and entry_name.endswith(".so"):
        parts = entry_name.split("/")
        abi = parts[1] if len(parts) > 2 else "unknown"
        return f"Native ({abi})"
    if entry_name.startswith("res/") or entry_name == "resources.arsc":
        return "Resources"
    if entry_name.startswith("assets/"):
        return "Assets"
    if entry_name.startswith("META-INF/"):
        return "META-INF & Signing"
    return "Other"


def analyze_apk(apk_path: Path) -> dict:
    if not apk_path.is_file():
        raise SystemExit(f"APK not found: {apk_path}")

    disk_bytes = apk_path.stat().st_size
    by_cat_compressed: dict[str, int] = defaultdict(int)
    by_cat_raw: dict[str, int] = defaultdict(int)
    entries: list[tuple[int, int, str]] = []

    with zipfile.ZipFile(apk_path) as zf:
        for info in zf.infolist():
            if info.is_dir():
                continue
            cat = categorize(info.filename)
            by_cat_compressed[cat] += info.compress_size
            by_cat_raw[cat] += info.file_size
            entries.append((info.compress_size, info.file_size, info.filename))

    entries.sort(reverse=True)
    return {
        "name": apk_path.name,
        "disk_bytes": disk_bytes,
        "compressed": dict(sorted(by_cat_compressed.items(), key=lambda kv: kv[1], reverse=True)),
        "raw": dict(by_cat_raw),
        "top_entries": entries[:10],
    }


def render_markdown(reports: list[dict]) -> str:
    lines = ["### APK Size Breakdown", ""]
    lines.append("| APK | Download Size | Native Libs | DEX | Resources | Assets | Other |")
    lines.append("| --- | ---: | ---: | ---: | ---: | ---: | ---: |")
    for rep in reports:
        comp = rep["compressed"]
        native_total = sum(v for k, v in comp.items() if k.startswith("Native ("))
        dex_total = comp.get("DEX (Kotlin/Java)", 0)
        res_total = comp.get("Resources", 0)
        assets_total = comp.get("Assets", 0)
        other_total = comp.get("META-INF & Signing", 0) + comp.get("Other", 0)
        lines.append(
            f"| `{rep['name']}` | **{format_mb(rep['disk_bytes'])}** | "
            f"{format_mb(native_total)} | {format_mb(dex_total)} | "
            f"{format_mb(res_total)} | {format_mb(assets_total)} | {format_mb(other_total)} |"
        )
    lines.append("")
    return "\n".join(lines)


def main() -> None:
    parser = argparse.ArgumentParser(description="Analyze Android APK size and enforce optional budgets.")
    parser.add_argument("--apk", action="append", required=True, type=Path, help="APK path (repeatable)")
    parser.add_argument("--max-mb", type=float, default=None, help="Optional maximum APK size budget in MiB")
    parser.add_argument("--github-summary", action="store_true", help="Append Markdown table to GITHUB_STEP_SUMMARY")
    args = parser.parse_args()

    reports = [analyze_apk(path) for path in args.apk]
    over_budget: list[str] = []

    for rep in reports:
        mb = rep["disk_bytes"] / (1024 * 1024)
        print(f"=== {rep['name']}: {format_mb(rep['disk_bytes'])} ({rep['disk_bytes']:,} bytes) ===")
        for cat, cbytes in rep["compressed"].items():
            rbytes = rep["raw"].get(cat, 0)
            print(f"  {cat:<22} compressed={format_mb(cbytes):>9}  uncompressed={format_mb(rbytes):>9}")
        print("  Top largest entries (compressed):")
        for cbytes, rbytes, name in rep["top_entries"][:5]:
            print(f"    {format_mb(cbytes):>9} (raw {format_mb(rbytes):>9})  {name}")
        if args.max_mb is not None and mb > args.max_mb:
            over_budget.append(f"{rep['name']} ({mb:.2f} MB > {args.max_mb:.2f} MB)")

    if args.github_summary:
        summary_path = os.environ.get("GITHUB_STEP_SUMMARY")
        if summary_path:
            with open(summary_path, "a", encoding="utf-8") as fh:
                fh.write("\n" + render_markdown(reports) + "\n")

    if over_budget:
        print("APK size budget exceeded: " + ", ".join(over_budget), file=sys.stderr)
        sys.exit(1)


if __name__ == "__main__":
    main()

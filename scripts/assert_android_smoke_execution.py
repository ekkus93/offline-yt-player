#!/usr/bin/env python3
"""Fail Android smoke if required packaged instrumentation test classes never ran."""

from __future__ import annotations

import argparse
import xml.etree.ElementTree as ET
from pathlib import Path


def executed_test_methods(root: Path) -> set[tuple[str, str]]:
    executed: set[tuple[str, str]] = set()
    for path in sorted(root.rglob("*.xml")):
        try:
            tree = ET.parse(path)
        except ET.ParseError as error:
            raise ValueError(f"unreadable Android instrumentation XML: {path}") from error
        for case in tree.iter("testcase"):
            class_name = case.get("classname") or ""
            if not class_name or not case.get("name"):
                continue
            if case.find("skipped") is None:
                # Gradle already fails the test task for failed cases. This guard
                # specifically catches zero-tests/entirely-skipped false greens.
                executed.add((class_name, case.get("name")))
    return executed


def method_statuses(root: Path) -> dict[tuple[str, str], str]:
    """Return passed, skipped or failed for every reported method.

    A method reported more than once takes its worst status.
    """
    rank = {"passed": 0, "skipped": 1, "failed": 2}
    statuses: dict[tuple[str, str], str] = {}
    for path in sorted(root.rglob("*.xml")):
        try:
            tree = ET.parse(path)
        except ET.ParseError as error:
            raise ValueError(f"unreadable Android instrumentation XML: {path}") from error
        for case in tree.iter("testcase"):
            key = (case.get("classname") or "", case.get("name") or "")
            if not all(key):
                continue
            if case.find("failure") is not None or case.find("error") is not None:
                status = "failed"
            elif case.find("skipped") is not None:
                status = "skipped"
            else:
                status = "passed"
            if key not in statuses or rank[status] > rank[statuses[key]]:
                statuses[key] = status
    return statuses


def report_methods(
    statuses: dict[tuple[str, str], str], classes: list[str], required: set[tuple[str, str]]
) -> None:
    """Print each method of the given classes with its status, then the counts."""
    for klass in sorted(set(classes)):
        rows = {name: status for (owner, name), status in statuses.items() if owner == klass}
        for owner, name in required:
            if owner == klass:
                rows.setdefault(name, "missing")
        for name, status in sorted(rows.items()):
            print(f"ANDROID_SMOKE_METHOD {status} {klass}#{name}")
        counts = " ".join(
            f"{status}={list(rows.values()).count(status)}"
            for status in ("passed", "skipped", "failed", "missing")
        )
        print(f"ANDROID_SMOKE_METHOD_COUNTS {klass} {counts}")


def executed_test_classes(root: Path) -> set[str]:
    return {class_name for class_name, _ in executed_test_methods(root)}


def missing_required_classes(root: Path, required: set[str]) -> list[str]:
    return sorted(required - executed_test_classes(root))


def missing_required_methods(root: Path, required: set[tuple[str, str]]) -> list[str]:
    """Required methods that did not pass: absent, skipped or failed."""
    statuses = method_statuses(root)
    return sorted(f"{klass}#{method}" for klass, method in required if statuses.get((klass, method)) != "passed")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--results-dir", type=Path, required=True)
    parser.add_argument("--required-class", action="append", required=True)
    parser.add_argument("--required-test", action="append", default=[], help="Required fully qualified CLASS#METHOD")
    parser.add_argument(
        "--report-methods", action="store_true", help="Print every method of the required classes with its status"
    )
    parser.add_argument(
        "--forbid-skips", action="store_true", help="Fail if any method of a required class was skipped or failed"
    )
    args = parser.parse_args()
    if not args.results_dir.is_dir():
        parser.error(f"instrumentation XML directory not found: {args.results_dir}")
    try:
        executed_methods = executed_test_methods(args.results_dir)
        statuses = method_statuses(args.results_dir)
    except ValueError as error:
        print(f"ANDROID_SMOKE_UNREADABLE_RESULTS {error}")
        return 1
    present = {klass for klass, _ in executed_methods}
    missing = sorted(set(args.required_class) - present)
    required_methods = set()
    for entry in args.required_test:
        if "#" not in entry:
            parser.error("--required-test must have CLASS#METHOD format")
        klass, method = entry.rsplit("#", 1)
        if not klass or not method:
            parser.error("--required-test must have CLASS#METHOD format")
        required_methods.add((klass, method))
    missing_methods = sorted(key for key in required_methods if statuses.get(key) != "passed")
    if args.report_methods:
        report_methods(statuses, args.required_class, required_methods)
    not_passed = []
    if args.forbid_skips:
        not_passed = sorted(
            f"{klass}#{name}"
            for (klass, name), status in statuses.items()
            if klass in args.required_class and status != "passed"
        )
    for entry in sorted(present):
        print(f"ANDROID_SMOKE_EXECUTED {entry}")
    if missing or missing_methods or not_passed:
        for entry in missing:
            print(f"ANDROID_SMOKE_MISSING_REQUIRED {entry}")
        for klass, method in missing_methods:
            print(f"ANDROID_SMOKE_MISSING_REQUIRED_TEST {klass}#{method}")
        for entry in not_passed:
            print(f"ANDROID_SMOKE_NOT_PASSED {entry}")
        return 1
    print(f"ANDROID_SMOKE_REQUIRED_CLASSES_OK count={len(set(args.required_class))}")
    if required_methods:
        print(f"ANDROID_SMOKE_REQUIRED_TESTS_OK count={len(required_methods)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

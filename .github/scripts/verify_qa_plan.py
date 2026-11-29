"""Validate requirement and test-case links in the QA-00 baseline."""

import argparse
import csv
from datetime import date
from pathlib import Path
import re


ROOT = Path(__file__).resolve().parents[2]
REQUIRED_ISSUES = set(range(8, 40))
REQUIRED_REQUIREMENTS = {
    *(f"A{i}" for i in range(1, 10)),
    *(f"U{i}" for i in range(1, 13)),
    *(f"PKG-{i:02}" for i in range(1, 8)),
    *(f"INF-{i:02}" for i in range(1, 4)),
    *(f"{prefix}{letter}" for prefix, letters in {
        "A1": "abcdef", "A3": "abcd", "A4": "abcd", "A5": "ab",
        "A7": "abc", "A8": "abc", "U6": "abcd", "U7": "ab",
        "U11": "abcdefgh", "U12": "abcdefg",
    }.items() for letter in letters),
}
CROSS_TESTERS = {"Phú": "Văn", "Văn": "Hiếu", "Hiếu": "Phú"}
REQUIRED_SMOKE = {
    "TC-QASMOKE-001", "TC-QASMOKE-002", "TC-QASMOKE-003",
    "TC-QASMOKE-004", "TC-QAGROUP-002",
}


def indexed_rows(path, key):
    with path.open(encoding="utf-8-sig", newline="") as input_file:
        rows = {}
        for line, row in enumerate(csv.DictReader(input_file), 2):
            value = row.get(key)
            if None in row or not value or value in rows:
                raise ValueError(f"{path.name}:{line}: malformed row or duplicate {key}")
            rows[value] = row
    if not rows:
        raise ValueError(f"{path.name} has no cases")
    return rows


def tokens(row, field):
    return {item.strip() for item in row[field].split(",") if item.strip()}


def validate(directory):
    cases = indexed_rows(directory / "qa-00-cases.csv", "id")
    matrix = indexed_rows(directory / "qa-00-requirements.csv", "requirement")
    if missing := REQUIRED_REQUIREMENTS - matrix.keys():
        raise ValueError(f"Missing requirements: {sorted(missing)}")
    reverse_links = {requirement: set() for requirement in matrix}
    issues = set()
    smoke = set()
    for case_id, row in cases.items():
        if not re.fullmatch(r"TC-[A-Z][A-Z0-9]*-\d{3}", case_id):
            raise ValueError(f"Malformed case ID: {case_id}")
        for field in ["feature_issue", "priority", "level", "suites", "data_id",
                      "developer", "assigned_tester", "preconditions", "steps",
                      "expected", "status"]:
            if not row[field] or not row[field].strip():
                raise ValueError(f"{case_id}: missing {field}")
        if CROSS_TESTERS.get(row["developer"]) != row["assigned_tester"]:
            raise ValueError(f"{case_id}: invalid cross-tester")
        if row["priority"] not in {"P0", "P1"} or row["level"] not in {
            "Unit", "Integration", "UI", "Acceptance", "Review", "CI"
        }:
            raise ValueError(f"{case_id}: invalid priority or test level")
        suites = tokens(row, "suites")
        if suites - {"baseline", "smoke", "regression"}:
            raise ValueError(f"{case_id}: invalid suite")
        if "smoke" in suites:
            smoke.add(case_id)
        if row["status"] not in {"Not run", "Blocked", "Fail", "Pass"}:
            raise ValueError(f"{case_id}: invalid status")
        if row["status"] != "Not run":
            for field in ["tester", "run_date", "build", "evidence", "actual"]:
                if not row[field] or not row[field].strip():
                    raise ValueError(f"{case_id}: status requires {field}")
            date.fromisoformat(row["run_date"])
            if row["tester"] != row["assigned_tester"]:
                raise ValueError(f"{case_id}: QA result requires the assigned tester")
        issues.add(int(row["feature_issue"]))
        requirements = tokens(row, "requirements")
        if not requirements or requirements - matrix.keys():
            raise ValueError(f"{case_id}: missing or unknown requirement reference")
        for requirement in requirements:
            reverse_links[requirement].add(case_id)

    if missing := REQUIRED_ISSUES - issues:
        raise ValueError(f"Missing feature issues: {sorted(missing)}")
    if missing := REQUIRED_SMOKE - smoke:
        raise ValueError(f"Missing smoke cases: {sorted(missing)}")
    for requirement, row in matrix.items():
        linked = reverse_links[requirement]
        if not row["description"] or not linked or linked != tokens(row, "test_cases"):
            raise ValueError(f"{requirement}: missing description or broken case links")
        expected_issues = {cases[case_id]["feature_issue"] for case_id in linked}
        if expected_issues != tokens(row, "feature_issues"):
            raise ValueError(f"{requirement}: incorrect issue links")
    return len(matrix), len(issues), len(cases), len(smoke)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--directory", type=Path, default=ROOT / "docs/testing")
    args = parser.parse_args()
    try:
        requirements, issues, cases, smoke = validate(args.directory)
    except (OSError, ValueError, KeyError) as error:
        parser.exit(1, f"QA-00 validation failed: {error}\n")
    print(f"QA-00 validation passed: {requirements} requirements, {issues} issues, "
          f"{cases} cases, {smoke} smoke cases.")


if __name__ == "__main__":
    main()

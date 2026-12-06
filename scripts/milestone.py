#!/usr/bin/env python3
"""
AetherFX Milestone & Sprint Tracker CLI.
Single source of truth: docs/milestones.json -> renders docs/MILESTONES.md & appends docs/PROGRESS_LOG.md.

Usage:
  python3 scripts/milestone.py status
  python3 scripts/milestone.py render
  python3 scripts/milestone.py set S01 done --note "Completed Sprint 01 scaffolding"
  python3 scripts/milestone.py gate M0 1 done
"""

import argparse
import datetime
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
JSON_PATH = ROOT / "docs" / "milestones.json"
MD_PATH = ROOT / "docs" / "MILESTONES.md"
LOG_PATH = ROOT / "docs" / "PROGRESS_LOG.md"

STATUS_ICON = {
    "done": "✅",
    "in_progress": "🚧",
    "blocked": "⛔",
    "pending": "⬜",
}


def load_data() -> dict:
    return json.loads(JSON_PATH.read_text(encoding="utf-8"))


def save_data(data: dict) -> None:
    JSON_PATH.write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


def progress_bar(done: int, total: int, width: int = 16) -> str:
    if total == 0:
        return "[" + "-" * width + "] 0%"
    pct = int(round((done / total) * 100))
    filled = int(round((done / total) * width))
    return "[" + "#" * filled + "-" * (width - filled) + f"] {pct}% ({done}/{total})"


def render_markdown(data: dict) -> str:
    all_sprints = [s for m in data["milestones"] for s in m["sprints"]]
    done_sprints = sum(1 for s in all_sprints if s["status"] == "done")
    all_gates = [g for m in data["milestones"] for g in m["gates"]]
    done_gates = sum(1 for g in all_gates if g["done"])

    lines = [
        f"# {data['project']} — Milestone & Sprint Tracker",
        "",
        f"> **Package ID:** `{data['package_id']}` | **Min SDK:** `{data['min_sdk']} (Android 9+)` | **License:** `{data['license']}`",
        f"> **Active Focus:** Milestone **`{data['active_milestone']}`** · Sprint **`{data['active_sprint']}`**",
        f"> **Overall Sprints:** `{progress_bar(done_sprints, len(all_sprints))}` · **Verification Gates:** `{progress_bar(done_gates, len(all_gates))}`",
        "",
        "*(Auto-generated from `docs/milestones.json` via `python3 scripts/milestone.py render` — jangan edit manual.)*",
        "",
        "---",
        "",
        "## Ringkasan Milestone",
        "",
        "| ID | Versi | Milestone | Sprints | Gates | Spec |",
        "| :--- | :--- | :--- | :--- | :--- | :--- |",
    ]

    for m in data["milestones"]:
        ms_done = sum(1 for s in m["sprints"] if s["status"] == "done")
        mg_done = sum(1 for g in m["gates"] if g["done"])
        spec_name = Path(m["spec"]).name
        lines.append(
            f"| **{m['id']}** | `{m['version']}` | {m['title']} | `{ms_done}/{len(m['sprints'])}` | `{mg_done}/{len(m['gates'])}` | [`{spec_name}`](plan/{spec_name}) |"
        )

    lines.append("")
    lines.append("---")
    lines.append("")

    for m in data["milestones"]:
        ms_done = sum(1 for s in m["sprints"] if s["status"] == "done")
        lines.append(f"## {m['id']} ({m['phase']} · `{m['version']}`) — {m['title']}")
        lines.append(f"**Progress:** `{progress_bar(ms_done, len(m['sprints']))}` · **Spec:** [`{m['spec']}`](../{m['spec']})")
        lines.append("")
        for s in m["sprints"]:
            icon = STATUS_ICON.get(s["status"], "⬜")
            lines.append(f"### {icon} {s['id']} — {s['title']} (`{s['status']}`)")
            mark = "x" if s["status"] == "done" else " "
            for t in s["tasks"]:
                lines.append(f"- [{mark}] {t}")
            lines.append("")
        lines.append("**Verification Gates:**")
        for g in m["gates"]:
            gmark = "x" if g["done"] else " "
            lines.append(f"- [{gmark}] **Gate {m['id']}.{g['id']}:** {g['text']}")
        lines.append("")

    return "\n".join(lines).rstrip() + "\n"


def append_log(entry: str) -> None:
    now = datetime.datetime.now().strftime("%Y-%m-%d %H:%M")
    if not LOG_PATH.exists():
        LOG_PATH.write_text("# AetherFX Progress Log\n\n", encoding="utf-8")
    with LOG_PATH.open("a", encoding="utf-8") as f:
        f.write(f"- **[{now}]** {entry}\n")


def cmd_status(data: dict) -> None:
    all_sprints = [s for m in data["milestones"] for s in m["sprints"]]
    done_sprints = sum(1 for s in all_sprints if s["status"] == "done")
    print(f"=== {data['project']} ({data['package_id']}, minSdk {data['min_sdk']}) ===")
    print(f"Overall Sprints : {progress_bar(done_sprints, len(all_sprints))}")
    print(f"Active Focus    : {data['active_milestone']} / {data['active_sprint']}")
    print("")
    for m in data["milestones"]:
        ms_done = sum(1 for s in m["sprints"] if s["status"] == "done")
        mg_done = sum(1 for g in m["gates"] if g["done"])
        print(f"  {m['id']} ({m['version']:10s}) {progress_bar(ms_done, len(m['sprints']), 10)} | Gates {mg_done}/{len(m['gates'])} | {m['title']}")
        for s in m["sprints"]:
            if s["status"] in ("in_progress", "blocked") or s["id"] == data["active_sprint"]:
                print(f"      -> {STATUS_ICON[s['status']]} {s['id']}: {s['title']} [{s['status']}]")


def main() -> None:
    parser = argparse.ArgumentParser(description="AetherFX Milestone Tracker")
    sub = parser.add_subparsers(dest="cmd", required=True)

    sub.add_parser("status", help="Show milestone dashboard")
    sub.add_parser("render", help="Regenerate docs/MILESTONES.md")

    p_set = sub.add_parser("set", help="Update sprint status")
    p_set.add_argument("sprint_id", help="e.g. S01")
    p_set.add_argument("status", choices=["pending", "in_progress", "done", "blocked"])
    p_set.add_argument("--note", default="", help="Optional progress log note")

    p_gate = sub.add_parser("gate", help="Update milestone verification gate")
    p_gate.add_argument("milestone_id", help="e.g. M0")
    p_gate.add_argument("gate_id", type=int, help="e.g. 1")
    p_gate.add_argument("state", choices=["done", "pending"])

    args = parser.parse_args()
    data = load_data()

    if args.cmd == "status":
        cmd_status(data)
    elif args.cmd == "render":
        MD_PATH.write_text(render_markdown(data), encoding="utf-8")
        print(f"Rendered {MD_PATH}")
    elif args.cmd == "set":
        found = False
        for m in data["milestones"]:
            for s in m["sprints"]:
                if s["id"].upper() == args.sprint_id.upper():
                    s["status"] = args.status
                    if args.status == "in_progress":
                        data["active_milestone"] = m["id"]
                        data["active_sprint"] = s["id"]
                    found = True
                    msg = f"Sprint `{s['id']}` ({s['title']}) → **`{args.status}`**"
                    if args.note:
                        msg += f" — {args.note}"
                    append_log(msg)
        if not found:
            raise SystemExit(f"Sprint {args.sprint_id} not found")
        # Advance active_sprint to next pending if current marked done
        if args.status == "done":
            for m in data["milestones"]:
                for s in m["sprints"]:
                    if s["status"] in ("in_progress", "pending"):
                        data["active_milestone"] = m["id"]
                        data["active_sprint"] = s["id"]
                        break
                else:
                    continue
                break
        save_data(data)
        MD_PATH.write_text(render_markdown(data), encoding="utf-8")
        cmd_status(data)
    elif args.cmd == "gate":
        found = False
        for m in data["milestones"]:
            if m["id"].upper() == args.milestone_id.upper():
                for g in m["gates"]:
                    if g["id"] == args.gate_id:
                        g["done"] = args.state == "done"
                        found = True
                        append_log(f"Gate `{m['id']}.{g['id']}` ({g['text']}) → **`{args.state}`**")
        if not found:
            raise SystemExit(f"Gate {args.milestone_id}.{args.gate_id} not found")
        save_data(data)
        MD_PATH.write_text(render_markdown(data), encoding="utf-8")
        cmd_status(data)


if __name__ == "__main__":
    main()

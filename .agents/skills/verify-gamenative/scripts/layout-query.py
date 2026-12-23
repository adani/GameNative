#!/usr/bin/env python3
"""Query and normalize Android UI trees from `android layout` JSON or `uiautomator dump` XML."""

from __future__ import annotations

import argparse
import json
import re
import sys
import xml.etree.ElementTree as ET
from typing import Any

BOUNDS_RE = re.compile(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]")
CENTER_RE = re.compile(r"\[(-?\d+),(-?\d+)\]")


def parse_bounds(bounds: str) -> tuple[int, int, int, int] | None:
    match = BOUNDS_RE.fullmatch(bounds.strip())
    if not match:
        return None
    return tuple(int(v) for v in match.groups())  # type: ignore[return-value]


def bounds_center(bounds: str) -> tuple[int, int] | None:
    parsed = parse_bounds(bounds)
    if parsed is None:
        return None
    x1, y1, x2, y2 = parsed
    return ((x1 + x2) // 2, (y1 + y2) // 2)


def node_center(node: dict[str, Any]) -> tuple[int, int] | None:
    center = node.get("center")
    if isinstance(center, str):
        match = CENTER_RE.fullmatch(center.strip())
        if match:
            return (int(match.group(1)), int(match.group(2)))
    elif isinstance(center, (list, tuple)) and len(center) == 2:
        return (int(center[0]), int(center[1]))
    bounds = node.get("bounds")
    if isinstance(bounds, str):
        return bounds_center(bounds)
    return None


def flatten_android_json(raw: Any) -> list[dict[str, Any]]:
    items: list[dict[str, Any]] = []

    def walk(obj: Any) -> None:
        if isinstance(obj, list):
            for child in obj:
                walk(child)
        elif isinstance(obj, dict):
            children = obj.get("children")
            entry = {k: v for k, v in obj.items() if k != "children"}
            if any(k in entry for k in ("text", "contentDesc", "resourceId", "bounds", "center", "class")):
                if "center" not in entry and isinstance(entry.get("bounds"), str):
                    c = bounds_center(entry["bounds"])
                    if c is not None:
                        entry["center"] = f"[{c[0]},{c[1]}]"
                items.append(entry)
            if isinstance(children, list):
                walk(children)

    walk(raw)
    return items


def parse_uiautomator_xml(xml_text: str) -> list[dict[str, Any]]:
    start = xml_text.find("<hierarchy")
    if start == -1:
        raise ValueError("Input does not contain a <hierarchy> XML document")
    end = xml_text.rfind("</hierarchy>")
    if end != -1:
        xml_text = xml_text[start : end + len("</hierarchy>")]
    else:
        xml_text = xml_text[start:]

    root = ET.fromstring(xml_text)
    items: list[dict[str, Any]] = []
    for elem in root.iter("node"):
        bounds = elem.attrib.get("bounds", "")
        c = bounds_center(bounds)
        interactions = [
            name
            for name in ("checkable", "clickable", "focusable", "scrollable", "long-clickable", "password")
            if elem.attrib.get(name) == "true"
        ]
        state = [
            name
            for name in ("checked", "focused", "selected")
            if elem.attrib.get(name) == "true"
        ]
        node: dict[str, Any] = {
            "class": elem.attrib.get("class", ""),
            "bounds": bounds,
        }
        if c is not None:
            node["center"] = f"[{c[0]},{c[1]}]"
        if elem.attrib.get("text"):
            node["text"] = elem.attrib["text"]
        if elem.attrib.get("content-desc"):
            node["contentDesc"] = elem.attrib["content-desc"]
        if elem.attrib.get("resource-id"):
            node["resourceId"] = elem.attrib["resource-id"]
        if interactions:
            node["interactions"] = interactions
        if state:
            node["state"] = state
        items.append(node)
    return items


def load_nodes(raw_text: str) -> list[dict[str, Any]]:
    stripped = raw_text.lstrip()
    if not stripped:
        raise ValueError("Empty layout input")
    if stripped.startswith("{") or stripped.startswith("["):
        return flatten_android_json(json.loads(stripped))
    if "<hierarchy" in raw_text:
        return parse_uiautomator_xml(raw_text)
    raise ValueError("Unrecognized layout format (expected android layout JSON or uiautomator XML)")


def find_matches(nodes: list[dict[str, Any]], query: str) -> list[dict[str, Any]]:
    exact: list[dict[str, Any]] = []
    partial: list[dict[str, Any]] = []
    q_lower = query.lower()
    for node in nodes:
        if node.get("off-screen") is True:
            continue
        text = str(node.get("text") or "")
        desc = str(node.get("contentDesc") or "")
        res_id = str(node.get("resourceId") or "")
        if text == query or desc == query or res_id == query:
            exact.append(node)
        elif (
            q_lower in text.lower()
            or q_lower in desc.lower()
            or (res_id and q_lower == res_id.lower())
        ):
            partial.append(node)
    return exact if exact else partial


def summarize_labels(nodes: list[dict[str, Any]], limit: int = 30) -> list[str]:
    seen: list[str] = []
    for node in nodes:
        for key in ("text", "contentDesc"):
            val = str(node.get(key) or "").strip()
            if val and val not in seen:
                seen.append(val)
                if len(seen) >= limit:
                    return seen
    return seen


def main() -> int:
    parser = argparse.ArgumentParser(description="Normalize or query Android UI layout dumps.")
    parser.add_argument("--input", "-i", help="Input file path (defaults to stdin)")
    parser.add_argument("--normalize", action="store_true", help="Output normalized flat JSON list")
    parser.add_argument("--find", help="Find element by text, contentDesc, or resourceId")
    parser.add_argument("--index", type=int, default=0, help="0-based match index when multiple nodes match")
    parser.add_argument("--coords", action="store_true", help="With --find, print only '<x> <y>'")
    args = parser.parse_args()

    raw_text = open(args.input, encoding="utf-8").read() if args.input else sys.stdin.read()
    try:
        nodes = load_nodes(raw_text)
    except Exception as exc:
        print(f"error: failed to parse layout: {exc}", file=sys.stderr)
        return 2

    if args.normalize:
        print(json.dumps(nodes, indent=2, ensure_ascii=False))
        return 0

    if args.find is not None:
        matches = find_matches(nodes, args.find)
        if not matches:
            labels = summarize_labels(nodes)
            print(
                f"error: no UI element matching {args.find!r}. Visible labels: {labels}",
                file=sys.stderr,
            )
            return 1
        if args.index < 0 or args.index >= len(matches):
            print(
                f"error: match index {args.index} out of range (found {len(matches)} matches for {args.find!r})",
                file=sys.stderr,
            )
            return 1
        chosen = matches[args.index]
        center = node_center(chosen)
        if args.coords:
            if center is None:
                print(f"error: matched node has no bounds/center: {chosen}", file=sys.stderr)
                return 1
            print(f"{center[0]} {center[1]}")
            return 0
        out = dict(chosen)
        if center is not None:
            out["resolvedCenter"] = [center[0], center[1]]
        print(json.dumps(out, indent=2, ensure_ascii=False))
        return 0

    print(json.dumps(nodes, indent=2, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

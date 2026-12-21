#!/usr/bin/env python3
"""Generate a single static index.html for the RADIOKNOP S3 downloads bucket."""

from __future__ import annotations

import argparse
from collections import defaultdict
from dataclasses import dataclass
from datetime import datetime, timezone
import html
import json
from pathlib import Path
import re
from typing import Any
from urllib.parse import quote


SEMVER_RE = re.compile(
    r"^[vV]?(\d+(?:\.\d+)*)(?:-(\d+))?(?:-([0-9A-Za-z.-]+))?(?:\+.*)?$"
)

LOGO_SVG = (
    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 96 96" '
    'width="40" height="40" aria-hidden="true">'
    '<rect width="96" height="96" rx="18" fill="#171717"/>'
    '<path fill="#AED9E7" d="M16,16 H27 V21.5 H38 V27 H49 V32.5 H60 V38 H71 '
    'V43.5 H82 V52.5 H71 V58 H60 V63.5 H49 V69 H38 V74.5 H27 V80 H16 Z"/>'
    "</svg>"
)

STYLESHEET = """\
:root {
  color-scheme: dark;
  --bg: #111111;
  --surface: #171717;
  --surface-alt: #1f1f1f;
  --border: #2c2c2c;
  --text: #f2f5f7;
  --muted: #9aa7ae;
  --accent: #aed9e7;
  --accent-text: #111111;
}
* { box-sizing: border-box; }
body {
  margin: 0;
  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
  background: var(--bg);
  color: var(--text);
  line-height: 1.5;
}
main {
  max-width: 860px;
  margin: 0 auto;
  padding: 28px 16px 48px;
}
header {
  display: flex;
  align-items: center;
  gap: 14px;
  margin-bottom: 24px;
}
header h1 {
  margin: 0;
  font-size: 1.5rem;
  letter-spacing: 0.02em;
}
header p {
  margin: 2px 0 0;
  color: var(--muted);
  font-size: 0.95rem;
}
.card {
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 14px;
  padding: 20px;
  margin-bottom: 24px;
}
.hero {
  border-color: rgba(174, 217, 231, 0.35);
}
.hero-header {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  margin-bottom: 14px;
}
.badge {
  display: inline-block;
  background: rgba(174, 217, 231, 0.14);
  color: var(--accent);
  border: 1px solid rgba(174, 217, 231, 0.35);
  border-radius: 999px;
  padding: 3px 10px;
  font-size: 0.85rem;
  font-weight: 600;
}
.actions {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
}
.btn-primary {
  display: inline-block;
  background: var(--accent);
  color: var(--accent-text);
  text-decoration: none;
  font-weight: 700;
  padding: 11px 18px;
  border-radius: 10px;
}
.btn-primary:hover { filter: brightness(1.07); }
.btn-secondary {
  display: inline-block;
  color: var(--accent);
  border: 1px solid var(--border);
  text-decoration: none;
  padding: 10px 14px;
  border-radius: 10px;
  font-size: 0.92rem;
}
.btn-secondary:hover { border-color: var(--accent); }
.meta {
  margin-top: 12px;
  color: var(--muted);
  font-size: 0.88rem;
}
.note {
  margin-top: 14px;
  padding: 12px 14px;
  border-radius: 10px;
  background: var(--surface-alt);
  color: var(--muted);
  font-size: 0.88rem;
}
h2 {
  margin: 28px 0 12px;
  font-size: 1.12rem;
  color: var(--accent);
}
details {
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 12px;
  margin-bottom: 10px;
  overflow: hidden;
}
summary {
  cursor: pointer;
  padding: 13px 16px;
  font-weight: 600;
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  list-style: none;
}
summary::-webkit-details-marker { display: none; }
summary:hover { background: var(--surface-alt); }
.summary-meta {
  color: var(--muted);
  font-weight: 400;
  font-size: 0.86rem;
}
.file-list {
  list-style: none;
  margin: 0;
  padding: 0;
  border-top: 1px solid var(--border);
}
.file-row {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  align-items: center;
  gap: 8px 16px;
  padding: 11px 16px;
  border-bottom: 1px solid var(--border);
}
.file-row:last-child { border-bottom: none; }
.file-row a {
  color: var(--text);
  text-decoration: none;
  font-weight: 500;
  word-break: break-all;
}
.file-row a:hover {
  color: var(--accent);
  text-decoration: underline;
}
.file-meta {
  color: var(--muted);
  font-size: 0.85rem;
  white-space: nowrap;
}
footer {
  margin-top: 36px;
  color: var(--muted);
  font-size: 0.84rem;
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  gap: 8px;
}
footer a { color: var(--accent); text-decoration: none; }
footer a:hover { text-decoration: underline; }
"""


@dataclass(frozen=True)
class S3Entry:
    rel_path: str
    size: int
    last_modified: str

    @property
    def filename(self) -> str:
        return self.rel_path.rsplit("/", 1)[-1]


def normalize_prefix(prefix: str) -> str:
    stripped = prefix.strip("/")
    return f"{stripped}/" if stripped else ""


def parse_s3_objects(payload: dict[str, Any], prefix: str = "") -> list[S3Entry]:
    norm_prefix = normalize_prefix(prefix)
    entries: list[S3Entry] = []

    for obj in payload.get("Contents") or []:
        key = str(obj.get("Key") or "")
        if norm_prefix and not key.startswith(norm_prefix):
            continue

        rel_path = key[len(norm_prefix):] if norm_prefix else key
        if not rel_path or rel_path.endswith("/"):
            continue
        if rel_path == "index.html":
            continue
        if any(part.startswith(".") for part in rel_path.split("/")):
            continue

        entries.append(
            S3Entry(
                rel_path=rel_path,
                size=max(0, int(obj.get("Size") or 0)),
                last_modified=str(obj.get("LastModified") or ""),
            )
        )

    return entries


def semver_sort_key(tag: str) -> tuple[int, tuple[int, ...], int, str, str]:
    match = SEMVER_RE.match(tag.strip())
    if not match:
        return (0, (), 0, "", tag)
    numbers = tuple(int(part) for part in match.group(1).split("."))
    if match.group(2) is not None:
        numbers = numbers + (int(match.group(2)),)
    prerelease = match.group(3)
    is_stable = 1 if prerelease is None else 0
    return (1, numbers, is_stable, prerelease or "", tag)


def format_size(size_bytes: int) -> str:
    if size_bytes < 1024:
        return f"{size_bytes} B"
    value = float(size_bytes)
    for unit in ("KB", "MB", "GB", "TB"):
        value /= 1024.0
        if value < 1024.0 or unit == "TB":
            return f"{value:.1f} {unit}"
    return f"{size_bytes} B"


def format_timestamp(raw: str) -> str:
    if not raw:
        return ""
    try:
        parsed = datetime.fromisoformat(raw.replace("Z", "+00:00"))
        utc_dt = parsed.astimezone(timezone.utc)
        return utc_dt.strftime("%Y-%m-%d %H:%M UTC")
    except ValueError:
        return raw


def encode_href(rel_path: str) -> str:
    return quote(rel_path, safe="/")


def _sort_folder_entries(entries: list[S3Entry]) -> list[S3Entry]:
    def key(entry: S3Entry) -> tuple[int, str]:
        lower = entry.filename.lower()
        if lower.endswith(".apk"):
            rank = 0
        elif lower.endswith(".aab"):
            rank = 1
        elif "sha256" in lower:
            rank = 2
        else:
            rank = 3
        return (rank, lower)

    return sorted(entries, key=key)


def _render_file_row(entry: S3Entry, display_name: str | None = None) -> str:
    label = html.escape(display_name or entry.filename)
    href = html.escape(encode_href(entry.rel_path), quote=True)
    meta_parts = [format_size(entry.size)]
    ts = format_timestamp(entry.last_modified)
    if ts:
        meta_parts.append(ts)
    meta_text = html.escape(" · ".join(meta_parts))
    return (
        f'<li class="file-row">'
        f'<a href="{href}">{label}</a>'
        f'<span class="file-meta">{meta_text}</span>'
        f"</li>"
    )


def _render_latest_section(latest_entries: list[S3Entry], latest_tag: str) -> str:
    apk_entry = next((e for e in latest_entries if e.filename.lower().endswith(".apk")), None)
    if apk_entry is None:
        return ""

    checksum_entry = next((e for e in latest_entries if "sha256" in e.filename.lower()), None)
    tag_badge = f'<span class="badge">{html.escape(latest_tag)}</span>' if latest_tag else ""
    apk_href = html.escape(encode_href(apk_entry.rel_path), quote=True)
    checksum_btn = ""
    if checksum_entry is not None:
        sum_href = html.escape(encode_href(checksum_entry.rel_path), quote=True)
        checksum_btn = f'<a class="btn-secondary" href="{sum_href}">SHA-256 checksum</a>'

    meta_parts = [apk_entry.filename, format_size(apk_entry.size)]
    ts = format_timestamp(apk_entry.last_modified)
    if ts:
        meta_parts.append(ts)
    meta_line = html.escape(" · ".join(meta_parts))

    return (
        '<section class="card hero">'
        '<div class="hero-header">'
        "<strong>Nieuwste Android &amp; Android Auto APK</strong>"
        f"{tag_badge}"
        "</div>"
        '<div class="actions">'
        f'<a class="btn-primary" href="{apk_href}">Download nieuwste APK</a>'
        f"{checksum_btn}"
        "</div>"
        f'<div class="meta">{meta_line}</div>'
        '<div class="note">'
        "Tip voor Android Auto bij handmatige APK-installatie: schakel op je telefoon onder "
        "<strong>Android Auto → Instellingen → Versie (10× tikken) → Ontwikkelaarsinstellingen</strong> "
        "de optie <strong>Onbekende bronnen</strong> in zodat RADIOKNOP op het autodashboard verschijnt."
        "</div>"
        "</section>"
    )


def _render_releases_section(releases: dict[str, list[S3Entry]]) -> str:
    if not releases:
        return ""

    ordered_tags = sorted(releases.keys(), key=semver_sort_key, reverse=True)
    blocks: list[str] = ["<h2>Releases</h2>"]
    for idx, tag in enumerate(ordered_tags):
        files = _sort_folder_entries(releases[tag])
        newest_ts = max((e.last_modified for e in files if e.last_modified), default="")
        ts_label = format_timestamp(newest_ts)
        count_label = f"{len(files)} bestand" if len(files) == 1 else f"{len(files)} bestanden"
        summary_meta = f"{count_label} · {ts_label}" if ts_label else count_label
        open_attr = " open" if idx == 0 else ""
        rows = "".join(_render_file_row(entry) for entry in files)
        blocks.append(
            f"<details{open_attr}>"
            f"<summary><span>{html.escape(tag)}</span>"
            f'<span class="summary-meta">{html.escape(summary_meta)}</span></summary>'
            f'<ul class="file-list">{rows}</ul>'
            "</details>"
        )
    return "".join(blocks)


def _render_other_folders_section(other_groups: dict[str, list[S3Entry]]) -> str:
    if not other_groups:
        return ""

    blocks: list[str] = ["<h2>Overige mappen &amp; bestanden</h2>"]
    for folder in sorted(other_groups.keys()):
        files = sorted(other_groups[folder], key=lambda e: e.rel_path.lower())
        folder_label = "/" if folder == "" else f"{folder}/"
        count_label = f"{len(files)} bestand" if len(files) == 1 else f"{len(files)} bestanden"
        rows = "".join(
            _render_file_row(entry, display_name=entry.rel_path if folder == "" else entry.filename)
            for entry in files
        )
        blocks.append(
            "<details open>"
            f"<summary><span>{html.escape(folder_label)}</span>"
            f'<span class="summary-meta">{html.escape(count_label)}</span></summary>'
            f'<ul class="file-list">{rows}</ul>'
            "</details>"
        )
    return "".join(blocks)


def _categorize_entries(
    entries: list[S3Entry],
) -> tuple[list[S3Entry], dict[str, list[S3Entry]], dict[str, list[S3Entry]]]:
    latest_entries: list[S3Entry] = []
    releases: dict[str, list[S3Entry]] = defaultdict(list)
    other_groups: dict[str, list[S3Entry]] = defaultdict(list)

    for entry in entries:
        parts = entry.rel_path.split("/")
        if len(parts) == 2 and parts[0] == "latest":
            latest_entries.append(entry)
        elif len(parts) >= 3 and parts[0] == "releases":
            releases[parts[1]].append(entry)
        else:
            folder = "/".join(parts[:-1])
            other_groups[folder].append(entry)

    return latest_entries, releases, other_groups


def render_index_html(
    entries: list[S3Entry],
    latest_tag: str = "",
    generated_at: str | None = None,
) -> str:
    latest_entries, releases, other_groups = _categorize_entries(entries)
    resolved_tag = latest_tag
    if not resolved_tag and releases:
        resolved_tag = sorted(releases.keys(), key=semver_sort_key, reverse=True)[0]

    timestamp = generated_at or datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    updated_label = html.escape(format_timestamp(timestamp))

    body_sections = [
        _render_latest_section(latest_entries, resolved_tag),
        _render_releases_section(releases),
        _render_other_folders_section(other_groups),
    ]
    content_html = "".join(section for section in body_sections if section)
    if not content_html:
        content_html = '<section class="card"><p>Nog geen bestanden beschikbaar in deze bucket.</p></section>'

    return (
        "<!DOCTYPE html>\n"
        '<html lang="nl">\n'
        "<head>\n"
        '  <meta charset="utf-8">\n'
        '  <meta name="viewport" content="width=device-width, initial-scale=1">\n'
        "  <title>RADIOKNOP — Downloads</title>\n"
        f"  <style>\n{STYLESHEET}  </style>\n"
        "</head>\n"
        "<body>\n"
        "  <main>\n"
        "    <header>\n"
        f"      {LOGO_SVG}\n"
        "      <div>\n"
        "        <h1>RADIOKNOP Downloads</h1>\n"
        "        <p>Android Auto &amp; Android APK-releases voor RADIOKNOP.NL</p>\n"
        "      </div>\n"
        "    </header>\n"
        f"    {content_html}\n"
        "    <footer>\n"
        f"      <span>Bijgewerkt: {updated_label}</span>\n"
        '      <span><a href="https://www.radioknop.nl">radioknop.nl</a> · '
        '<a href="https://github.com/radioknop/radioknop-android-auto">GitHub</a></span>\n'
        "    </footer>\n"
        "  </main>\n"
        "</body>\n"
        "</html>\n"
    )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Generate static index.html from S3 list-objects-v2 JSON.")
    parser.add_argument("--input", required=True, help="Path to JSON output from aws s3api list-objects-v2")
    parser.add_argument("--output", required=True, help="Destination path for generated index.html")
    parser.add_argument("--prefix", default="", help="Optional S3 key prefix to strip from object keys")
    parser.add_argument("--latest-tag", default="", help="Optional latest release tag label (e.g. v0.26.12.2)")
    args = parser.parse_args(argv)

    raw_text = Path(args.input).read_text(encoding="utf-8").strip()
    payload: dict[str, Any] = json.loads(raw_text) if raw_text else {}
    entries = parse_s3_objects(payload, prefix=args.prefix)
    html_output = render_index_html(entries, latest_tag=args.latest_tag)

    output_path = Path(args.output)
    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_text(html_output, encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

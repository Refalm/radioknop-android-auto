import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from generate_s3_index import (
    S3Entry,
    format_size,
    parse_s3_objects,
    render_index_html,
    semver_sort_key,
)


class GenerateS3IndexTest(unittest.TestCase):
    def test_parse_strips_prefix_and_excludes_index_dirs_and_dotfiles(self):
        payload = {
            "Contents": [
                {"Key": "android-auto/", "Size": 0, "LastModified": "2026-12-04T10:00:00Z"},
                {"Key": "android-auto/index.html", "Size": 4096, "LastModified": "2026-12-04T10:00:00Z"},
                {"Key": "android-auto/.hidden", "Size": 10, "LastModified": "2026-12-04T10:00:00Z"},
                {"Key": "android-auto/releases/.keep", "Size": 0, "LastModified": "2026-12-04T10:00:00Z"},
                {
                    "Key": "android-auto/latest/radioknop-latest.apk",
                    "Size": 21_147_052,
                    "LastModified": "2026-12-04T12:00:00Z",
                },
                {
                    "Key": "other-prefix/ignored.apk",
                    "Size": 123,
                    "LastModified": "2026-12-04T12:00:00Z",
                },
            ]
        }

        entries = parse_s3_objects(payload, prefix="/android-auto/")

        self.assertEqual(len(entries), 1)
        self.assertEqual(entries[0].rel_path, "latest/radioknop-latest.apk")
        self.assertEqual(entries[0].size, 21_147_052)

    def test_semver_sort_orders_numeric_versions_and_prereleases_correctly(self):
        tags = [
            "v0.26.12.2",
            "v0.26.12.6",
            "v0.26.12-7",
            "v0.26.12-10",
            "v0.26.12-7-rc.1",
            "v0.26.12.2-rc.1",
            "v0.26.12.1",
            "v1.0.0",
        ]
        ordered = sorted(tags, key=semver_sort_key, reverse=True)
        self.assertEqual(
            ordered,
            [
                "v1.0.0",
                "v0.26.12-10",
                "v0.26.12-7",
                "v0.26.12-7-rc.1",
                "v0.26.12.6",
                "v0.26.12.2",
                "v0.26.12.2-rc.1",
                "v0.26.12.1",
            ],
        )

    def test_format_size_human_readable(self):
        self.assertEqual(format_size(0), "0 B")
        self.assertEqual(format_size(96), "96 B")
        self.assertEqual(format_size(1536), "1.5 KB")
        self.assertEqual(format_size(21_147_052), "20.2 MB")

    def test_render_index_html_highlights_latest_sorts_releases_and_lists_other_folders(self):
        entries = [
            S3Entry("latest/radioknop-latest.apk", 21_000_000, "2026-12-04T16:00:00Z"),
            S3Entry("latest/SHA256SUMS.txt", 96, "2026-12-04T16:00:00Z"),
            S3Entry("releases/v0.26.12.1/radioknop-0.26.12.1-debug.apk", 20_500_000, "2026-12-03T22:55:34Z"),
            S3Entry("releases/v0.26.12.1/SHA256SUMS.txt", 96, "2026-12-03T22:55:34Z"),
            S3Entry("releases/v0.26.12.10/radioknop-0.26.12.10.apk", 21_200_000, "2026-12-05T09:00:00Z"),
            S3Entry("releases/v0.26.12.2/radioknop-0.26.12.2.apk", 21_000_000, "2026-12-04T16:00:00Z"),
            S3Entry("docs/handleiding.pdf", 102_400, "2026-12-04T15:00:00Z"),
            S3Entry("changelog.txt", 512, "2026-12-04T15:00:00Z"),
        ]

        html_out = render_index_html(
            entries,
            latest_tag="v0.26.12.10",
            generated_at="2026-12-05T09:01:00Z",
        )

        # Primary download card points to relative latest APK and checksums
        self.assertIn('href="latest/radioknop-latest.apk"', html_out)
        self.assertIn('href="latest/SHA256SUMS.txt"', html_out)
        self.assertIn("v0.26.12.10", html_out)

        # Releases sorted newest SemVer first (v0.26.12.10 before v0.26.12.2 before v0.26.12.1)
        pos_10 = html_out.index("releases/v0.26.12.10/radioknop-0.26.12.10.apk")
        pos_2 = html_out.index("releases/v0.26.12.2/radioknop-0.26.12.2.apk")
        pos_1 = html_out.index("releases/v0.26.12.1/radioknop-0.26.12.1-debug.apk")
        self.assertLess(pos_10, pos_2)
        self.assertLess(pos_2, pos_1)

        # Other folders and root files also appear in the single root index
        self.assertIn('href="docs/handleiding.pdf"', html_out)
        self.assertIn('href="changelog.txt"', html_out)
        self.assertIn('href="https://github.com/radioknop/radioknop-android-auto"', html_out)

    def test_render_escapes_html_and_url_encodes_special_characters(self):
        entries = [
            S3Entry("extras/radio #1 <test>.apk", 4096, "2026-12-04T10:00:00Z"),
        ]

        html_out = render_index_html(entries, generated_at="2026-12-04T10:00:00Z")

        self.assertNotIn("<test>", html_out)
        self.assertIn("&lt;test&gt;", html_out)
        self.assertIn('href="extras/radio%20%231%20%3Ctest%3E.apk"', html_out)

    def test_render_handles_empty_bucket_gracefully(self):
        html_out = render_index_html([], generated_at="2026-12-04T10:00:00Z")
        self.assertIn("<!DOCTYPE html>", html_out)
        self.assertIn("RADIOKNOP", html_out)

    def test_cli_generates_output_file_from_list_objects_json(self):
        script_path = Path(__file__).resolve().parent / "generate_s3_index.py"
        sample_json = {
            "Contents": [
                {
                    "Key": "releases/v0.26.12.2/radioknop-0.26.12.2.apk",
                    "Size": 10_485_760,
                    "LastModified": "2026-12-04T16:00:00Z",
                },
                {
                    "Key": "latest/radioknop-latest.apk",
                    "Size": 10_485_760,
                    "LastModified": "2026-12-04T16:00:00Z",
                },
            ]
        }

        with tempfile.TemporaryDirectory() as tmp:
            in_file = Path(tmp) / "objects.json"
            out_file = Path(tmp) / "index.html"
            in_file.write_text(json.dumps(sample_json), encoding="utf-8")

            proc = subprocess.run(
                [
                    sys.executable,
                    str(script_path),
                    "--input",
                    str(in_file),
                    "--output",
                    str(out_file),
                    "--prefix",
                    "",
                    "--latest-tag",
                    "v0.26.12.2",
                ],
                capture_output=True,
                text=True,
                check=False,
            )

            self.assertEqual(proc.returncode, 0, msg=proc.stderr)
            content = out_file.read_text(encoding="utf-8")
            self.assertIn('href="latest/radioknop-latest.apk"', content)
            self.assertIn("releases/v0.26.12.2/radioknop-0.26.12.2.apk", content)


if __name__ == "__main__":
    unittest.main()

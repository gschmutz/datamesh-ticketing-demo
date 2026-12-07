from pathlib import Path

import pytest

from knowledge import okf

GOOD = """---
type: Article
title: Paper jam
description: What to do.
tags: [printer, hardware]
language: en
audience: public
status: stable
verified:
  - {by: "human:anna", at: "2026-11-20T09:00:00Z"}
stale_after: 2027-12-31T00:00:00Z
---
Intro text.

## Symptoms
Paper jam in tray 2.
"""


def write(tmp_path, name, text):
    f = tmp_path / name
    f.parent.mkdir(parents=True, exist_ok=True)
    f.write_text(text, encoding="utf-8")
    return f


def test_parses_a_valid_article(tmp_path):
    f = write(tmp_path, "en/printers/paper-jam.md", GOOD)
    a = okf.parse(tmp_path, f)
    assert a.id == "en/printers/paper-jam"
    assert (a.type, a.title, a.language, a.audience, a.status) == ("Article", "Paper jam", "en", "PUBLIC", "STABLE")
    assert a.tags == ("printer", "hardware")
    assert a.verified == (("human:anna", 1795165200000),)
    assert a.stale_after == 1830211200000
    assert a.body.startswith("Intro text.")
    assert a.searchable and a.trust == "human-reviewed"
    assert len(a.content_hash) == 64


def test_audience_defaults_to_internal_and_status_to_stable(tmp_path):
    f = write(tmp_path, "a.md", "---\ntype: Article\ntitle: T\nlanguage: de\n---\nBody")
    a = okf.parse(tmp_path, f)
    assert (a.audience, a.status, a.verified, a.stale_after) == ("INTERNAL", "STABLE", (), None)
    assert a.trust == "unverified"


@pytest.mark.parametrize("front", [
    "type: Article\nlanguage: en",                                   # no title
    "title: T\nlanguage: en",                                       # no type
    "type: Article\ntitle: T",                                      # no language
    "type: Article\ntitle: T\nlanguage: fr",                        # unknown language
    "type: Article\ntitle: T\nlanguage: en\naudience: everybody",   # unknown audience
    "type: Article\ntitle: T\nlanguage: en\nstatus: done",          # unknown status
    "type: Article\ntitle: T\nlanguage: en\nverified: [{by: x}]",   # verified without at
])
def test_rejects_invalid_front_matter(tmp_path, front):
    f = write(tmp_path, "a.md", f"---\n{front}\n---\nBody")
    with pytest.raises(okf.ArticleError):
        okf.parse(tmp_path, f)


def test_rejects_a_file_without_front_matter(tmp_path):
    with pytest.raises(okf.ArticleError):
        okf.parse(tmp_path, write(tmp_path, "a.md", "just text"))


def test_trust_tiers():
    assert okf.trust_tier((("human:anna", 1),)) == "human-reviewed"
    assert okf.trust_tier((("ci-bot", 1),)) == "machine-confirmed"
    assert okf.trust_tier(()) == "unverified"


def test_stale():
    assert okf.is_stale(1000, 2000) and not okf.is_stale(3000, 2000) and not okf.is_stale(None, 2000)


def test_millis_accepts_dates_and_zones():
    assert okf.millis("2026-01-01T00:00:00Z") == okf.millis("2026-01-01T00:00:00+00:00") == okf.millis("2026-01-01")
    assert okf.millis("2026-01-01T01:00:00+01:00") == okf.millis("2026-01-01T00:00:00Z")


def test_scan_skips_reserved_files_and_reports_broken_ones(tmp_path):
    write(tmp_path, "index.md", "---\nokf_version: '0.3'\n---\n# Bundle")
    write(tmp_path, "log.md", "## 2026-12-01\nchanged")
    write(tmp_path, "en/ok.md", GOOD)
    write(tmp_path, "en/broken.md", "no front matter")
    articles, errors = okf.scan(tmp_path)
    assert [a.id for a in articles] == ["en/ok"]
    assert len(errors) == 1 and "broken" in errors[0]

"""Reads one Knowledge Article: an OKF v0.3 Markdown file with YAML front matter.

Only what the knowledge base needs of OKF: the front matter keys type, title, description, tags, status, verified,
stale_after, superseded_by, plus our own keys language and audience. index.md and log.md are reserved names, not articles.
Standard library and PyYAML only, so the parser can be tested without the rest of the service.
"""
import hashlib
import re
from dataclasses import dataclass, field
from datetime import date, datetime, timezone
from pathlib import Path

import yaml

RESERVED = {"index.md", "log.md"}
LANGUAGES = ("en", "de")
AUDIENCES = ("INTERNAL", "PUBLIC")
STATUSES = ("DRAFT", "STABLE", "DEPRECATED")
_FRONT = re.compile(r"\A---\s*\n(.*?)\n---\s*\n?(.*)\Z", re.S)


class ArticleError(ValueError):
    """The file is not a valid Knowledge Article."""


@dataclass(frozen=True)
class Article:
    id: str                       # path inside the bundle without .md, e.g. en/printers/paper-jam
    type: str
    title: str
    description: str | None
    language: str
    audience: str                 # INTERNAL | PUBLIC
    status: str                   # DRAFT | STABLE | DEPRECATED
    tags: tuple
    verified: tuple               # ((by, epoch millis), ...)
    stale_after: int | None       # epoch millis
    superseded_by: str | None
    body: str
    content_hash: str

    @property
    def searchable(self) -> bool:
        return self.status == "STABLE"

    @property
    def trust(self) -> str:
        return trust_tier(self.verified)


def trust_tier(verified) -> str:
    """OKF trust tiers derived from verified: human-reviewed (a human: actor), machine-confirmed, or unverified."""
    if any(str(by).startswith("human:") for by, _ in verified):
        return "human-reviewed"
    return "machine-confirmed" if verified else "unverified"


def is_stale(stale_after: int | None, now_ms: int) -> bool:
    return stale_after is not None and stale_after < now_ms


def millis(value) -> int:
    """An ISO 8601 instant, as YAML gives it (datetime, date or text), as epoch milliseconds; no zone means UTC."""
    if isinstance(value, datetime):
        dt = value
    elif isinstance(value, date):
        dt = datetime(value.year, value.month, value.day)
    else:
        dt = datetime.fromisoformat(str(value).replace("Z", "+00:00"))
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=timezone.utc)
    return int(dt.timestamp() * 1000)


def article_id(root: Path, file: Path) -> str:
    return file.relative_to(root).with_suffix("").as_posix()


def is_article_file(file: Path) -> bool:
    return file.suffix == ".md" and file.name not in RESERVED


def parse(root: Path, file: Path) -> Article:
    raw = file.read_bytes()
    text = raw.decode("utf-8")
    m = _FRONT.match(text)
    if not m:
        raise ArticleError(f"{file}: no YAML front matter")
    try:
        meta = yaml.safe_load(m.group(1)) or {}
    except yaml.YAMLError as e:
        raise ArticleError(f"{file}: invalid front matter: {e}") from e
    if not isinstance(meta, dict):
        raise ArticleError(f"{file}: front matter is not a mapping")
    where = article_id(root, file)

    def need(key):
        if not meta.get(key):
            raise ArticleError(f"{where}: front matter key '{key}' is required")
        return meta[key]

    typ = str(need("type"))
    title = str(need("title"))
    language = str(need("language"))
    if language not in LANGUAGES:
        raise ArticleError(f"{where}: language must be one of {LANGUAGES}, not '{language}'")
    audience = str(meta.get("audience", "internal")).upper()      # a file that says nothing is internal
    if audience not in AUDIENCES:
        raise ArticleError(f"{where}: audience must be internal or public, not '{meta.get('audience')}'")
    status = str(meta.get("status", "stable")).upper()
    if status not in STATUSES:
        raise ArticleError(f"{where}: status must be draft, stable or deprecated, not '{meta.get('status')}'")
    tags = meta.get("tags") or []
    if not isinstance(tags, list):
        raise ArticleError(f"{where}: tags must be a list")
    verified = []
    for v in meta.get("verified") or []:
        if not isinstance(v, dict) or "by" not in v or "at" not in v:
            raise ArticleError(f"{where}: every verified entry needs by and at")
        verified.append((str(v["by"]), millis(v["at"])))
    return Article(
        id=where, type=typ, title=title,
        description=str(meta["description"]) if meta.get("description") else None,
        language=language, audience=audience, status=status, tags=tuple(str(t) for t in tags),
        verified=tuple(verified),
        stale_after=millis(meta["stale_after"]) if meta.get("stale_after") else None,
        superseded_by=str(meta["superseded_by"]) if meta.get("superseded_by") else None,
        body=m.group(2).strip(), content_hash=hashlib.sha256(raw).hexdigest())


def scan(root: Path):
    """(articles, errors) of every article file below root. A broken file is reported, never fatal."""
    articles, errors = [], []
    for file in sorted(root.rglob("*.md")):
        if not is_article_file(file):
            continue
        try:
            articles.append(parse(root, file))
        except (ArticleError, UnicodeDecodeError, ValueError) as e:
            errors.append(str(e))
    return articles, errors

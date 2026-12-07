"""Cuts an article into the pieces that are embedded: one per section (ADR 0014, design decision q7).

Split at second-level headings; text before the first heading is the section "Overview". A section longer than
MAX_CHARS is split further at paragraph boundaries. Every piece is embedded with the article title and tags in front,
so a section called "Fix" does not lose what it fixes. A search shows the best piece of an article as its snippet.
"""
import re
from dataclasses import dataclass

MAX_CHARS = 1200
_HEADING = re.compile(r"^##\s+(.+?)\s*$", re.M)


@dataclass(frozen=True)
class Chunk:
    index: int
    section: str
    text: str          # what a reader sees as the snippet
    embed_text: str    # what is embedded: title, tags, section, text


def _sections(article):
    body = article.body
    marks = list(_HEADING.finditer(body))
    intro_end = marks[0].start() if marks else len(body)
    intro = body[:intro_end].strip()
    if article.description:
        intro = (article.description + "\n\n" + intro).strip()
    out = [("Overview", intro)] if intro else []
    for i, m in enumerate(marks):
        end = marks[i + 1].start() if i + 1 < len(marks) else len(body)
        text = body[m.end():end].strip()
        if text:
            out.append((m.group(1), text))
    return out


def _split(text, limit):
    if len(text) <= limit:
        return [text]
    parts, current = [], ""
    for para in re.split(r"\n\s*\n", text):
        while len(para) > limit:                       # one huge paragraph: cut at the last space before the limit
            cut = para.rfind(" ", 0, limit)
            cut = cut if cut > 0 else limit
            if current:
                parts.append(current)
                current = ""
            parts.append(para[:cut].strip())
            para = para[cut:].strip()
        if current and len(current) + len(para) + 2 > limit:
            parts.append(current)
            current = para
        else:
            current = f"{current}\n\n{para}" if current else para
    if current:
        parts.append(current)
    return parts


def chunk(article, max_chars: int = MAX_CHARS):
    prefix = article.title + (f" ({', '.join(article.tags)})" if article.tags else "")
    chunks = []
    for section, text in _sections(article):
        for piece in _split(text, max_chars):
            chunks.append(Chunk(len(chunks), section, piece, f"{prefix}\n{section}\n\n{piece}"))
    if not chunks:                                       # an article without any text still has its title
        chunks.append(Chunk(0, "Overview", article.title, prefix))
    return chunks

from knowledge import chunker, okf


def article(body, description="Short description.", tags=("printer", "hardware")):
    return okf.Article("en/printers/paper-jam", "Article", "Paper jam", description, "en", "PUBLIC", "STABLE",
                       tags, (), None, None, body, "0" * 64)


BODY = """Overview sentence.

## Symptoms
Paper jam in tray 2.

## Fix
Open the cover and remove the paper.
"""


def test_one_chunk_per_section_with_overview_first():
    chunks = chunker.chunk(article(BODY))
    assert [c.section for c in chunks] == ["Overview", "Symptoms", "Fix"]
    assert [c.index for c in chunks] == [0, 1, 2]
    assert "Short description." in chunks[0].text and "Overview sentence." in chunks[0].text


def test_embed_text_carries_title_tags_and_section():
    c = chunker.chunk(article(BODY))[2]
    assert c.embed_text.startswith("Paper jam (printer, hardware)\nFix\n\n")
    assert c.text == "Open the cover and remove the paper."


def test_long_section_is_split_at_paragraphs():
    paras = "\n\n".join(f"Paragraph {i} " + "word " * 40 for i in range(10))
    chunks = chunker.chunk(article(f"## Fix\n{paras}"), max_chars=500)
    fixes = [c for c in chunks if c.section == "Fix"]
    assert len(fixes) > 1 and all(len(c.text) <= 500 for c in fixes)
    assert "".join(c.text for c in fixes).count("Paragraph") == 10


def test_article_without_headings_is_one_overview_chunk():
    chunks = chunker.chunk(article("Only text here.", description=None))
    assert [(c.section, c.text) for c in chunks] == [("Overview", "Only text here.")]


def test_one_huge_paragraph_is_cut_by_length():
    chunks = chunker.chunk(article("word " * 1000, description=None), max_chars=300)
    assert len(chunks) > 1 and all(len(c.text) <= 300 for c in chunks)


def test_empty_article_still_has_a_chunk():
    chunks = chunker.chunk(article("", description=None))
    assert len(chunks) == 1 and chunks[0].text == "Paper jam"

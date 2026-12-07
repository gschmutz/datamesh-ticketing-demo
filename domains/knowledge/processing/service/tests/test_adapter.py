"""The adapter's decisions (what to publish, when to deprecate, when to tombstone) with a fake producer."""
from knowledge import adapter

ARTICLE = """---
type: Article
title: {title}
language: en
audience: public
status: {status}
---
Body of {title}.
"""


class FakeProducer:
    def __init__(self):
        self.sent = []

    def produce(self, topic, key, value):
        self.sent.append((key.decode(), value))

    def flush(self):
        pass


def make(tmp_path, tombstone_after=100.0):
    clock = {"now": 1000.0}
    producer = FakeProducer()
    a = adapter.Adapter(tmp_path, producer, lambda record, ctx: record, tombstone_after, clock=lambda: clock["now"])
    return a, producer, clock


def put(tmp_path, name, title="T", status="stable"):
    f = tmp_path / name
    f.parent.mkdir(parents=True, exist_ok=True)
    f.write_text(ARTICLE.format(title=title, status=status))
    return f


def test_publishes_new_articles_once(tmp_path):
    put(tmp_path, "en/a.md")
    a, producer, _ = make(tmp_path)
    a.sync()
    a.sync()
    assert [k for k, _ in producer.sent] == ["en/a"]
    assert producer.sent[0][1]["status"] == "STABLE" and producer.sent[0][1]["audience"] == "PUBLIC"


def test_republishes_a_changed_article(tmp_path):
    f = put(tmp_path, "en/a.md", title="One")
    a, producer, _ = make(tmp_path)
    a.sync()
    f.write_text(ARTICLE.format(title="Two", status="stable"))
    a.sync()
    assert [r["title"] for _, r in producer.sent] == ["One", "Two"]


def test_a_deleted_file_is_deprecated_then_tombstoned(tmp_path):
    f = put(tmp_path, "en/a.md")
    a, producer, clock = make(tmp_path)
    a.sync()
    f.unlink()
    a.sync()
    assert producer.sent[-1][0] == "en/a" and producer.sent[-1][1]["status"] == "DEPRECATED"
    clock["now"] += 50
    a.sync()
    assert len(producer.sent) == 2                       # not due yet
    clock["now"] += 60
    a.sync()
    assert producer.sent[-1] == ("en/a", None)           # the tombstone
    a.sync()
    assert len(producer.sent) == 3                       # and nothing more afterwards


def test_a_file_that_comes_back_cancels_the_tombstone(tmp_path):
    f = put(tmp_path, "en/a.md")
    a, producer, clock = make(tmp_path)
    a.sync()
    f.unlink()
    a.sync()
    put(tmp_path, "en/a.md")
    a.sync()
    assert producer.sent[-1][1]["status"] == "STABLE"
    clock["now"] += 500
    a.sync()
    assert producer.sent[-1][1] is not None


def test_what_is_already_on_the_topic_is_not_published_again_and_missing_files_are_noticed(tmp_path):
    put(tmp_path, "en/a.md")
    first, p1, _ = make(tmp_path)
    first.sync()
    restarted, p2, _ = make(tmp_path)
    restarted.published = dict(first.published)
    restarted.published["en/gone"] = {**first.published["en/a"], "id": "en/gone", "contentHash": "x"}
    restarted.sync()
    assert [(k, r["status"]) for k, r in p2.sent] == [("en/gone", "DEPRECATED")]


def test_a_broken_file_is_skipped_not_fatal(tmp_path):
    (tmp_path / "en").mkdir()
    (tmp_path / "en" / "broken.md").write_text("no front matter")
    put(tmp_path, "en/ok.md")
    a, producer, _ = make(tmp_path)
    assert a.sync() == (1, 1)
    assert [k for k, _ in producer.sent] == ["en/ok"]


def test_draft_and_deprecated_files_are_published_with_their_status(tmp_path):
    put(tmp_path, "en/d.md", status="draft")
    put(tmp_path, "en/x.md", status="deprecated")
    a, producer, _ = make(tmp_path)
    a.sync()
    assert {k: r["status"] for k, r in producer.sent} == {"en/d": "DRAFT", "en/x": "DEPRECATED"}

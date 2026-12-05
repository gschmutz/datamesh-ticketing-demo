"""Offline tests of the mapping; run: python -m unittest discover -s tests (from the adapter folder)."""
import json
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from conversation_adapter import DEFAULT_SCHEMA, transform  # noqa: E402

SCHEMA = json.loads(DEFAULT_SCHEMA.read_text(encoding="utf-8"))
SAMPLE = json.loads((Path(__file__).resolve().parents[3] / "input-ports/bot-webhook/samples/aristech-sample.json").read_text(encoding="utf-8"))
NOW = 1_800_000_000_000


class MappingTest(unittest.TestCase):
    def test_sample_is_mapped_to_english_fields(self):
        r = transform(SAMPLE, SCHEMA, NOW)
        self.assertEqual(r["reason"], "Allgemeine Frage zur Ortsabwesenheit")
        self.assertEqual(r["customerNumber"], "777A456789")
        self.assertEqual(r["postalCode"], "69115")
        self.assertEqual(r["priority"], 5)  # "5" coerced to int
        self.assertEqual(r["channel"], "VOICE")
        self.assertEqual(r["receivedAt"], NOW)
        self.assertIsNone(r["ticketId"])

    def test_placeholder_call_id_is_replaced_and_original_kept(self):
        r = transform(SAMPLE, SCHEMA, NOW)
        self.assertEqual(r["sourceConversationId"], "Aristech AI-Suite")
        self.assertRegex(r["conversationId"], r"^[0-9a-f-]{36}$")

    def test_real_call_id_is_kept(self):
        r = transform({**SAMPLE, "callID": "call-20261204-0001"}, SCHEMA, NOW)
        self.assertEqual(r["conversationId"], "call-20261204-0001")
        self.assertIsNone(r["sourceConversationId"])

    def test_ticket_reference_is_passed_through(self):
        self.assertEqual(transform({**SAMPLE, "ticketId": 42}, SCHEMA, NOW)["ticketId"], 42)

    def test_result_is_valid_avro(self):
        from fastavro import parse_schema
        from fastavro.validation import validate
        validate(transform(SAMPLE, SCHEMA, NOW), parse_schema(SCHEMA))

    def test_unknown_fields_are_dropped_and_missing_optionals_default(self):
        payload = {"callID": "x", "extra": 1, "userData": {"anliegen": "Frage", "unbekannt": True}}
        r = transform(payload, SCHEMA, NOW)
        self.assertNotIn("extra", r)
        self.assertIsNone(r["request"])
        self.assertFalse(r["threat"])


if __name__ == "__main__":
    unittest.main()

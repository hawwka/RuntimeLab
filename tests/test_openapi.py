import unittest
from pathlib import Path

import yaml
from jsonschema import Draft202012Validator


class SnapshotTimelineTest(unittest.TestCase):
    def test_event_name_matches_data(self):
        document = yaml.safe_load(
            (Path(__file__).resolve().parents[1] / "docs/openapi.yaml").read_text(encoding="utf-8")
        )
        validator = Draft202012Validator(
            {
                "components": document["components"],
                "$ref": "#/components/schemas/SnapshotEvent/allOf/1/properties/payload/properties/timeline/items",
            },
            format_checker=Draft202012Validator.FORMAT_CHECKER,
        )
        payloads = {
            "gc": {
                "gcId": 7,
                "name": "G1New",
                "cause": "G1 Evacuation Pause",
                "cycleDurationMs": 3.125,
                "pauseDurationMs": 0.75,
                "beforeHeapBytes": 5242880,
                "afterHeapBytes": None,
            },
            "state": {
                "workerStatus": "READY",
                "runStatus": "IDLE",
                "runId": None,
                "config": None,
                "allocatedPayloadBytesThisRun": 0,
                "retainedPayloadBytes": 0,
                "retainedObjectCount": 0,
                "stopReason": None,
                "retentionExpiresAt": None,
            },
            "notice": {"code": "GC_REQUESTED", "message": "Explicit GC requested", "runId": None},
            "worker": {"workerStatus": "STARTING", "workerIdentity": None, "failureReason": None},
        }
        for data_type, payload in payloads.items():
            data = {
                "workerEpoch": "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
                "sequence": 1,
                "occurredAt": "2026-01-01T00:00:00Z",
                "receivedAt": "2026-01-01T00:00:01Z",
                "payload": payload,
            }
            for event in payloads:
                with self.subTest(event=event, data_type=data_type):
                    entry = {"event": event, "data": data}
                    self.assertEqual(validator.is_valid(entry), event == data_type)


if __name__ == "__main__":
    unittest.main()

import json
import tempfile
import unittest
from argparse import Namespace
from pathlib import Path

from hebrew_pack import jobs, read_cues, validated


class HebrewPackTest(unittest.TestCase):
    def test_preserves_vtt_and_ssa_time(self):
        header, vtt = read_cues(b"WEBVTT\nX-TIMESTAMP-MAP=LOCAL:00:00:00.000,MPEGTS:90000\n\n1\n00:00.019 --> 00:02.312\nGood morning!")
        self.assertIn("MPEGTS:90000", header)
        self.assertEqual((19, 2312), (vtt[0]["startMs"], vtt[0]["endMs"]))
        _, ass = read_cues(b"[Events]\nFormat: Layer, Start, End, Text\nDialogue: 0,0:00:03.17,0:00:04.22,Look, there!")
        self.assertEqual((3170, 4220, "Look, there!"), (ass[0]["startMs"], ass[0]["endMs"], ass[0]["en"]))

    def test_reuses_completed_work_and_rejects_wrong_ids(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "english.srt").write_text("1\n00:00:00,100 --> 00:00:01,230\nGood morning!\n", encoding="utf-8")
            manifest = root / "manifest.json"
            manifest.write_text(json.dumps({
                "authorized": True, "rights": "Original test dialogue",
                "episodes": [{"anilistId": 42, "season": 1, "episode": 1, "title": "Example", "english": "english.srt"}],
            }), encoding="utf-8")
            args = Namespace(command="prepare", manifest=manifest, work=root / "work")
            _, episodes = jobs(args)
            rows, response = episodes[0][1][0]
            response.write_text(json.dumps([{"id": 1, "he": "בוקר טוב!"}]), encoding="utf-8")
            prompt = response.with_name("batch-001.prompt.md")
            prompt.write_text("Keep this existing draft", encoding="utf-8")
            jobs(args)
            self.assertEqual("Keep this existing draft", prompt.read_text(encoding="utf-8"))
            self.assertEqual(1230, validated(rows, response)[0]["endMs"])
            response.write_text(json.dumps([{"id": 2, "he": "בוקר טוב!"}]), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "cue IDs"):
                validated(rows, response)


if __name__ == "__main__":
    unittest.main()

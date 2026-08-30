import sqlite3
import tempfile
import unittest
from contextlib import closing
from pathlib import Path

from cleanup_progress import cleanup_progress_records
from server import initialize_database, utc_timestamp


class CleanupProgressTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.root = Path(self.temporary.name)
        self.media = self.root / "media"
        self.database = self.root / "progress.db"
        (self.media / "Existing Show").mkdir(parents=True)
        (self.media / "Existing Show" / "Episode 01.mp4").write_bytes(b"video")
        initialize_database(self.database)

        rows = [
            ("roku-one", "Existing Show/Episode 01.mp4"),
            ("roku-one", "Deleted Show/Episode 01.mp4"),
            ("roku-two", "Deleted Show/Episode 01.mp4"),
            ("roku-one", "../outside.mp4"),
        ]
        with closing(sqlite3.connect(self.database)) as connection:
            connection.executemany(
                """INSERT INTO playback_progress
                   (device_id, media_id, position_seconds, duration_seconds,
                    completed, updated_at)
                   VALUES (?, ?, 100, 1000, 0, ?)""",
                [(device_id, media_id, utc_timestamp()) for device_id, media_id in rows],
            )
            connection.commit()

    def tearDown(self):
        self.temporary.cleanup()

    def record_count(self):
        with closing(sqlite3.connect(self.database)) as connection:
            return connection.execute(
                "SELECT COUNT(*) FROM playback_progress"
            ).fetchone()[0]

    def test_dry_run_does_not_delete_records(self):
        result = cleanup_progress_records(self.media, self.database, dry_run=True)
        self.assertEqual(result["checked_records"], 4)
        self.assertEqual(result["stale_records"], 3)
        self.assertEqual(result["deleted_records"], 0)
        self.assertEqual(self.record_count(), 4)

    def test_cleanup_deletes_only_records_for_missing_media(self):
        result = cleanup_progress_records(self.media, self.database)
        self.assertEqual(result["deleted_records"], 3)
        self.assertEqual(self.record_count(), 1)

        with closing(sqlite3.connect(self.database)) as connection:
            remaining = connection.execute(
                "SELECT device_id, media_id FROM playback_progress"
            ).fetchone()
        self.assertEqual(remaining, ("roku-one", "Existing Show/Episode 01.mp4"))
        self.assertTrue((self.media / "Existing Show" / "Episode 01.mp4").is_file())


if __name__ == "__main__":
    unittest.main()

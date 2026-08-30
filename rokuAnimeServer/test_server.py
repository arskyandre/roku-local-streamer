import http.client
import json
import sqlite3
import socket
import tempfile
import threading
import time
import unittest
from contextlib import closing
from pathlib import Path
from urllib.parse import quote

import server


class ProgressServerTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = tempfile.TemporaryDirectory()
        cls.root = Path(cls.temporary.name)
        cls.media = cls.root / "media"
        cls.database = cls.root / "progress.db"
        (cls.media / "Show A").mkdir(parents=True)
        (cls.media / "Show B").mkdir(parents=True)
        (cls.media / "Toggle Show" / "Nested").mkdir(parents=True)
        (cls.media / "Show A" / "Episode 01.mp4").write_bytes(b"video-a")
        (cls.media / "Show B" / "Episode 01.mp4").write_bytes(b"video-b")
        (cls.media / "Toggle Show" / "Episode 01.mp4").write_bytes(b"video-d")
        (cls.media / "Toggle Show" / "Episode 02.mp4").write_bytes(b"video-e")
        (cls.media / "Toggle Show" / "Nested" / "Episode 03.mp4").write_bytes(b"video-f")
        (cls.media / "Standalone.mp4").write_bytes(b"video-c")

        class TestHandler(server.MediaServerHandler):
            media_directory = cls.media
            database_path = cls.database

            def log_message(self, format, *args):
                pass

        cls.httpd = server.create_server("127.0.0.1", 0, TestHandler)
        cls.port = cls.httpd.server_address[1]
        cls.thread = threading.Thread(target=cls.httpd.serve_forever, daemon=True)
        cls.thread.start()

    @classmethod
    def tearDownClass(cls):
        cls.httpd.shutdown()
        cls.httpd.server_close()
        cls.thread.join(timeout=5)
        cls.temporary.cleanup()

    def setUp(self):
        with closing(sqlite3.connect(self.database)) as connection:
            connection.execute("DELETE FROM playback_progress")
            connection.commit()

    def request(self, method, path, body=None, headers=None):
        connection = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        if isinstance(body, dict):
            body = json.dumps(body)
            headers = {**(headers or {}), "Content-Type": "application/json"}
        connection.request(method, path, body=body, headers=headers or {})
        response = connection.getresponse()
        raw = response.read()
        status = response.status
        connection.close()
        return status, json.loads(raw.decode("utf-8"))

    @staticmethod
    def progress_payload(device="roku-one", media="Show A/Episode 01.mp4",
                         position=120, duration=1200, completed=False):
        return {"device_id": device, "media_id": media, "position_seconds": position,
                "duration_seconds": duration, "completed": completed}

    def save(self, **changes):
        payload = self.progress_payload(**changes)
        return self.request("POST", "/api/progress", payload)

    def get_progress(self, device="roku-one", media="Show A/Episode 01.mp4"):
        path = "/api/progress?device_id=" + quote(device) + "&media_id=" + quote(media)
        return self.request("GET", path)

    def test_default_progress_for_untouched_video(self):
        status, result = self.get_progress()
        self.assertEqual(status, 200)
        self.assertEqual(result["position_seconds"], 0)
        self.assertEqual(result["percent"], 0)
        self.assertFalse(result["completed"])
        self.assertIsNone(result["updated_at"])

    def test_create_and_update_progress(self):
        status, created = self.save(position=120, duration=1000)
        self.assertEqual(status, 200)
        self.assertEqual(created["percent"], 12)
        status, updated = self.save(position=400, duration=1000)
        self.assertEqual(status, 200)
        self.assertEqual(updated["position_seconds"], 400)
        self.assertEqual(updated["percent"], 40)
        self.assertEqual(self.get_progress()[1]["position_seconds"], 400)

    def test_persistence_after_database_reopen(self):
        self.save(position=321, duration=1000)
        server.initialize_database(self.database)
        with closing(sqlite3.connect(self.database)) as connection:
            row = connection.execute(
                "SELECT position_seconds FROM playback_progress WHERE device_id = ? AND media_id = ?",
                ("roku-one", "Show A/Episode 01.mp4")).fetchone()
        self.assertEqual(row[0], 321)

    def test_progress_is_separate_for_each_device(self):
        self.save(device="roku-one", position=100)
        self.save(device="roku-two", position=700)
        self.assertEqual(self.get_progress("roku-one")[1]["position_seconds"], 100)
        self.assertEqual(self.get_progress("roku-two")[1]["position_seconds"], 700)

    def test_identically_named_videos_use_different_media_ids(self):
        self.save(media="Show A/Episode 01.mp4", position=100)
        self.save(media="Show B/Episode 01.mp4", position=600)
        self.assertEqual(self.get_progress(media="Show A/Episode 01.mp4")[1]["position_seconds"], 100)
        self.assertEqual(self.get_progress(media="Show B/Episode 01.mp4")[1]["position_seconds"], 600)

    def test_percentage_calculation_and_position_clamping(self):
        status, result = self.save(position=2500, duration=1000)
        self.assertEqual(status, 200)
        self.assertEqual(result["position_seconds"], 1000)
        self.assertEqual(result["percent"], 100)
        self.assertEqual(server.calculate_percent(5000, 1000), 100)
        self.assertEqual(server.calculate_percent(1, 0), 0)

    def test_completion_at_95_percent(self):
        self.assertTrue(self.save(position=950, duration=1000)[1]["completed"])

    def test_completion_in_final_30_seconds(self):
        result = self.save(position=71, duration=100)[1]
        self.assertTrue(result["completed"])
        self.assertEqual(result["percent"], 100)

    def test_explicit_completion(self):
        result = self.save(position=50, duration=1000, completed=True)[1]
        self.assertTrue(result["completed"])
        self.assertEqual(result["percent"], 100)

    def test_rewatch_clears_completed_state(self):
        self.save(position=1000, duration=1000, completed=True)
        result = self.save(position=80, duration=1000, completed=False)[1]
        self.assertFalse(result["completed"])
        self.assertEqual(result["percent"], 8)

    def test_library_manual_completion_toggle_with_unknown_duration(self):
        marked = self.save(position=0, duration=0, completed=True)[1]
        self.assertTrue(marked["completed"])
        self.assertEqual(marked["percent"], 100)

        reset = self.save(position=0, duration=0, completed=False)[1]
        self.assertFalse(reset["completed"])
        self.assertEqual(reset["percent"], 0)

    def test_invalid_json(self):
        status, result = self.request("POST", "/api/progress", "{broken",
                                      {"Content-Type": "application/json"})
        self.assertEqual(status, 400)
        self.assertIn("error", result)

    def test_missing_fields(self):
        status, _ = self.request("POST", "/api/progress", {"device_id": "roku-one"})
        self.assertEqual(status, 400)
        payload = self.progress_payload()
        del payload["duration_seconds"]
        self.assertEqual(self.request("POST", "/api/progress", payload)[0], 400)

    def test_invalid_numeric_values(self):
        for value in (-1, "12", True, float("nan"), float("inf")):
            with self.subTest(value=value):
                status, _ = self.save(position=value)
                self.assertEqual(status, 400)

    def test_path_traversal(self):
        status, _ = self.save(media="../outside.mp4")
        self.assertEqual(status, 400)
        status, _ = self.get_progress(media="Show A/../Show B/Episode 01.mp4")
        self.assertEqual(status, 400)

    def test_nonexistent_media_file(self):
        status, _ = self.save(media="missing.mp4")
        self.assertEqual(status, 404)
        status, _ = self.get_progress(media="missing.mp4")
        self.assertEqual(status, 404)

    def test_library_contains_correct_progress(self):
        self.save(position=400, duration=1000)
        status, items = self.request("GET", "/api/library?path=Show%20A&device_id=roku-one")
        self.assertEqual(status, 200)
        video = items[0]
        self.assertEqual(video["media_id"], "Show A/Episode 01.mp4")
        self.assertEqual(video["progress"]["percent"], 40)
        self.assertEqual(video["progress"]["position_seconds"], 400)

    def test_library_returns_default_progress(self):
        status, items = self.request("GET", "/api/library?path=Show%20B&device_id=roku-one")
        self.assertEqual(status, 200)
        self.assertEqual(items[0]["progress"]["percent"], 0)
        self.assertIsNone(items[0]["progress"]["updated_at"])

    def test_library_without_device_id_remains_backward_compatible(self):
        status, items = self.request("GET", "/api/library?path=Show%20A")
        self.assertEqual(status, 200)
        self.assertIn("media_id", items[0])
        self.assertNotIn("progress", items[0])

    def test_folder_progress_is_completed_only_when_all_direct_videos_are_completed(self):
        self.save(media="Toggle Show/Episode 01.mp4", completed=True)
        status, items = self.request("GET", "/api/library?device_id=roku-one")
        self.assertEqual(status, 200)
        folder = next(item for item in items if item.get("path") == "Toggle Show")
        self.assertFalse(folder["progress"]["completed"])
        self.assertEqual(folder["progress"]["video_count"], 2)

        self.save(media="Toggle Show/Episode 02.mp4", completed=True)
        folder = next(item for item in self.request(
            "GET", "/api/library?device_id=roku-one")[1] if item.get("path") == "Toggle Show")
        self.assertTrue(folder["progress"]["completed"])
        self.assertEqual(folder["progress"]["percent"], 100)

    def test_folder_toggle_sets_all_direct_videos_to_one_state(self):
        self.save(media="Toggle Show/Episode 01.mp4", completed=True)
        status, result = self.request("POST", "/api/progress/folder-toggle", {
            "device_id": "roku-one", "path": "Toggle Show"
        })
        self.assertEqual(status, 200)
        self.assertTrue(result["completed"])
        self.assertEqual(result["updated_videos"], 2)
        self.assertTrue(self.get_progress(media="Toggle Show/Episode 01.mp4")[1]["completed"])
        self.assertTrue(self.get_progress(media="Toggle Show/Episode 02.mp4")[1]["completed"])
        self.assertFalse(self.get_progress(media="Toggle Show/Nested/Episode 03.mp4")[1]["completed"])

        status, result = self.request("POST", "/api/progress/folder-toggle", {
            "device_id": "roku-one", "path": "Toggle Show"
        })
        self.assertEqual(status, 200)
        self.assertFalse(result["completed"])
        self.assertFalse(self.get_progress(media="Toggle Show/Episode 01.mp4")[1]["completed"])
        self.assertFalse(self.get_progress(media="Toggle Show/Episode 02.mp4")[1]["completed"])

    def test_folder_toggle_rejects_invalid_or_missing_folders(self):
        payload = {"device_id": "roku-one", "path": "../outside"}
        self.assertEqual(self.request("POST", "/api/progress/folder-toggle", payload)[0], 400)
        payload["path"] = "Missing"
        self.assertEqual(self.request("POST", "/api/progress/folder-toggle", payload)[0], 404)


class DiscoveryTests(unittest.TestCase):
    def test_discovery_response_contains_http_endpoint(self):
        response = json.loads(server.discovery_response("192.168.1.20"))

        self.assertEqual(response, {
            "service": "roku-media-server",
            "version": 1,
            "name": "PC",
            "base_url": "http://192.168.1.20:8080",
        })

    def test_discovery_responder_answers_valid_queries_only(self):
        responder = server.DiscoveryResponder(port=0)
        responder.start()
        deadline = time.time() + 2
        while responder.socket is None and time.time() < deadline:
            time.sleep(0.01)

        self.assertIsNotNone(responder.socket)
        discovery_port = responder.socket.getsockname()[1]
        client = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        client.settimeout(1)
        try:
            client.sendto(b"not-a-discovery-query", ("127.0.0.1", discovery_port))
            with self.assertRaises(socket.timeout):
                client.recvfrom(1024)

            client.sendto(server.DISCOVERY_QUERY.encode("utf-8"), ("127.0.0.1", discovery_port))
            payload, _ = client.recvfrom(1024)
            response = json.loads(payload.decode("utf-8"))
            self.assertEqual(response["service"], "roku-media-server")
            self.assertEqual(response["base_url"], "http://127.0.0.1:8080")
        finally:
            client.close()
            responder.stop()
            responder.join(timeout=2)
        self.assertFalse(responder.is_alive())


if __name__ == "__main__":
    unittest.main()

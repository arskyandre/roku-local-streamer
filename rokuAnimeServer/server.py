from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
import json
import math
import sqlite3
import socket
import threading
from contextlib import closing
from datetime import datetime, timezone
from urllib.parse import unquote, quote, urlparse, parse_qs
from pathlib import Path, PurePosixPath

BASE_DIRECTORY = Path(__file__).resolve().parent
MEDIA_DIRECTORY = BASE_DIRECTORY / "media"
DATABASE_PATH = BASE_DIRECTORY / "playback_progress.db"
MAX_REQUEST_BODY = 16 * 1024
MAX_DEVICE_ID_LENGTH = 256
MAX_MEDIA_ID_LENGTH = 1024
DISCOVERY_PORT = 8765
DISCOVERY_QUERY = "ROKU_ANIME_DISCOVER|1"
SERVER_PORT = 8080


def utc_timestamp():
    return datetime.now(timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z")


def discovery_response(local_ip, http_port=SERVER_PORT, name="PC"):
    return json.dumps({
        "service": "roku-media-server",
        "version": 1,
        "name": name,
        "base_url": f"http://{local_ip}:{http_port}",
    }, separators=(",", ":"))


class DiscoveryResponder(threading.Thread):
    def __init__(self, http_port=SERVER_PORT, port=DISCOVERY_PORT, name="PC"):
        super().__init__(name="roku-anime-discovery", daemon=True)
        self.http_port = http_port
        self.port = port
        self.name_value = name
        self.stop_event = threading.Event()
        self.socket = None

    def run(self):
        discovery_socket = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        discovery_socket.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        discovery_socket.bind(("0.0.0.0", self.port))
        self.socket = discovery_socket
        discovery_socket.settimeout(0.5)
        try:
            while not self.stop_event.is_set():
                try:
                    payload, address = discovery_socket.recvfrom(512)
                except socket.timeout:
                    continue
                except OSError:
                    if self.stop_event.is_set():
                        break
                    raise
                if payload.decode("utf-8", errors="ignore").strip() != DISCOVERY_QUERY:
                    continue
                local_socket = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
                try:
                    local_socket.connect((address[0], 1))
                    local_ip = local_socket.getsockname()[0]
                finally:
                    local_socket.close()
                response = discovery_response(local_ip, self.http_port, self.name_value)
                discovery_socket.sendto(response.encode("utf-8"), address)
        finally:
            discovery_socket.close()
            self.socket = None

    def stop(self):
        self.stop_event.set()
        if self.socket is not None:
            self.socket.close()


def calculate_percent(position_seconds, duration_seconds, completed=False):
    if completed:
        return 100
    if duration_seconds <= 0:
        return 0
    return max(0, min(100, int(position_seconds * 100 / duration_seconds)))


def is_completed(position_seconds, duration_seconds, explicit_completed=False):
    if explicit_completed:
        return True
    if duration_seconds <= 0:
        return False
    return position_seconds >= duration_seconds * 0.95 or (
        duration_seconds >= 60 and position_seconds >= duration_seconds - 30
    )


def default_progress(device_id, media_id):
    return {"device_id": device_id, "media_id": media_id, "position_seconds": 0,
            "duration_seconds": 0, "percent": 0, "completed": False, "updated_at": None}


def row_to_progress(row):
    completed = bool(row[4])
    return {"device_id": row[0], "media_id": row[1], "position_seconds": row[2],
            "duration_seconds": row[3],
            "percent": calculate_percent(row[2], row[3], completed),
            "completed": completed, "updated_at": row[5]}


def initialize_database(database_path=DATABASE_PATH):
    database_path = Path(database_path)
    database_path.parent.mkdir(parents=True, exist_ok=True)
    with closing(sqlite3.connect(database_path)) as connection:
        connection.execute("""
            CREATE TABLE IF NOT EXISTS playback_progress (
                device_id TEXT NOT NULL,
                media_id TEXT NOT NULL,
                position_seconds REAL NOT NULL DEFAULT 0,
                duration_seconds REAL NOT NULL DEFAULT 0,
                completed INTEGER NOT NULL DEFAULT 0,
                updated_at TEXT NOT NULL,
                PRIMARY KEY (device_id, media_id)
            )
        """)
        connection.commit()


class MediaServerHandler(BaseHTTPRequestHandler):
    media_directory = MEDIA_DIRECTORY
    database_path = DATABASE_PATH

    def do_GET(self):
        parsed = urlparse(self.path)
        if parsed.path == "/api/status":
            self.handle_status()
        elif parsed.path == "/api/library":
            self.handle_library(parsed)
        elif parsed.path == "/api/progress":
            self.handle_get_progress(parsed)
        elif parsed.path.startswith("/videos/"):
            self.handle_video(parsed.path)
        elif parsed.path.startswith("/thumbnails/"):
            self.handle_thumbnail(parsed.path)
        else:
            self.send_json_error(404, "Recurso não encontrado")

    def do_POST(self):
        request_path = urlparse(self.path).path
        if request_path == "/api/progress":
            self.handle_save_progress()
        elif request_path == "/api/progress/folder-toggle":
            self.handle_toggle_folder_progress()
        else:
            self.send_json_error(404, "Recurso não encontrado")

    def send_json(self, status, value):
        response = json.dumps(value, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(response)))
        self.end_headers()
        try:
            self.wfile.write(response)
        except (ConnectionResetError, ConnectionAbortedError, BrokenPipeError):
            pass

    def send_json_error(self, status, message):
        self.send_json(status, {"error": message})

    def get_connection(self):
        connection = sqlite3.connect(self.database_path, timeout=10)
        connection.execute("PRAGMA busy_timeout = 10000")
        return connection

    def validate_identifier(self, value, name, maximum_length):
        if not isinstance(value, str) or not value.strip():
            raise ValueError(f"{name} é obrigatório")
        if len(value) > maximum_length:
            raise ValueError(f"{name} é muito longo")
        return value.strip()

    def resolve_media_id(self, media_id):
        media_id = self.validate_identifier(media_id, "media_id", MAX_MEDIA_ID_LENGTH)
        if "\\" in media_id or media_id.startswith("/"):
            raise ValueError("media_id inválido")
        posix_path = PurePosixPath(media_id)
        parts = posix_path.parts
        if not parts or any(part in ("", ".", "..") for part in parts):
            raise ValueError("media_id inválido")
        if posix_path.as_posix() != media_id:
            raise ValueError("media_id inválido")
        media_root = Path(self.media_directory).resolve()
        target = media_root.joinpath(*parts).resolve()
        if target == media_root or media_root not in target.parents:
            raise ValueError("media_id inválido")
        if target.suffix.lower() != ".mp4" or not target.is_file():
            raise FileNotFoundError
        return media_id

    def resolve_folder_path(self, relative_path):
        relative_path = self.validate_identifier(relative_path, "path", MAX_MEDIA_ID_LENGTH)
        if "\\" in relative_path or relative_path.startswith("/"):
            raise ValueError("path inválido")
        posix_path = PurePosixPath(relative_path)
        parts = posix_path.parts
        if not parts or any(part in ("", ".", "..") for part in parts):
            raise ValueError("path inválido")
        if posix_path.as_posix() != relative_path:
            raise ValueError("path inválido")
        media_root = Path(self.media_directory).resolve()
        target = media_root.joinpath(*parts).resolve()
        if target == media_root or media_root not in target.parents:
            raise ValueError("path inválido")
        if not target.is_dir():
            raise FileNotFoundError
        return relative_path, target

    @staticmethod
    def parse_number(value, name):
        if isinstance(value, bool) or not isinstance(value, (int, float)):
            raise ValueError(f"{name} deve ser um número não negativo")
        number = float(value)
        if not math.isfinite(number) or number < 0:
            raise ValueError(f"{name} deve ser um número não negativo")
        return number

    def handle_thumbnail(self, request_path):
        requested = unquote(request_path[len("/thumbnails/"):])
        media_root = Path(self.media_directory).resolve()
        target = (media_root / requested).resolve()
        if target == media_root or media_root not in target.parents:
            self.send_json_error(403, "Acesso negado")
            return
        if not target.is_file() or target.name not in ("thumb.jpg", "thumb.png"):
            self.send_json_error(404, "Miniatura não encontrada")
            return
        data = target.read_bytes()
        self.send_response(200)
        self.send_header("Content-Type", "image/jpeg" if target.suffix.lower() == ".jpg" else "image/png")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        try:
            self.wfile.write(data)
        except (ConnectionResetError, ConnectionAbortedError, BrokenPipeError):
            pass

    def handle_video(self, request_path):
        requested = unquote(request_path[len("/videos/"):])
        media_root = Path(self.media_directory).resolve()
        target = (media_root / requested).resolve()
        if target == media_root or media_root not in target.parents:
            self.send_json_error(403, "Acesso negado")
            return
        if not target.is_file() or target.suffix.lower() != ".mp4":
            self.send_json_error(404, "Vídeo não encontrado")
            return
        size = target.stat().st_size
        range_header = self.headers.get("Range")
        if range_header is None:
            self.send_response(200)
            self.send_header("Content-Type", "video/mp4")
            self.send_header("Content-Length", str(size))
            self.send_header("Accept-Ranges", "bytes")
            self.end_headers()
            with target.open("rb") as source:
                while True:
                    chunk = source.read(64 * 1024)
                    if not chunk:
                        break
                    try:
                        self.wfile.write(chunk)
                    except (ConnectionResetError, ConnectionAbortedError, BrokenPipeError):
                        return
            return
        try:
            if not range_header.startswith("bytes="):
                raise ValueError
            value = range_header[len("bytes="):]
            if "," in value:
                raise ValueError
            start_text, end_text = value.split("-", 1)
            if start_text:
                start = int(start_text)
                end = int(end_text) if end_text else size - 1
            else:
                suffix_length = int(end_text)
                if suffix_length <= 0:
                    raise ValueError
                start, end = max(0, size - suffix_length), size - 1
            if start < 0 or start >= size or start > end:
                raise ValueError
            end = min(end, size - 1)
        except (ValueError, TypeError):
            self.send_response(416)
            self.send_header("Content-Range", f"bytes */{size}")
            self.end_headers()
            return
        length = end - start + 1
        self.send_response(206)
        self.send_header("Content-Type", "video/mp4")
        self.send_header("Content-Length", str(length))
        self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        self.send_header("Accept-Ranges", "bytes")
        self.end_headers()
        with target.open("rb") as source:
            source.seek(start)
            remaining = length
            while remaining > 0:
                chunk = source.read(min(64 * 1024, remaining))
                if not chunk:
                    break
                try:
                    self.wfile.write(chunk)
                except (ConnectionResetError, ConnectionAbortedError, BrokenPipeError):
                    return
                remaining -= len(chunk)

    def handle_library(self, parsed):
        query = parse_qs(parsed.query, keep_blank_values=True)
        relative_path = query.get("path", [""])[0]
        device_id = query.get("device_id", [None])[0]
        if device_id is not None:
            try:
                device_id = self.validate_identifier(device_id, "device_id", MAX_DEVICE_ID_LENGTH)
            except ValueError as error:
                self.send_json_error(400, str(error))
                return
        media_root = Path(self.media_directory).resolve()
        requested = (media_root / relative_path).resolve()
        if requested != media_root and media_root not in requested.parents:
            self.send_json_error(403, "Acesso negado")
            return
        if not requested.is_dir():
            self.send_json_error(404, "Pasta não encontrada")
            return
        entries = list(requested.iterdir())
        current_thumbnail = ""
        for child in entries:
            if child.is_file() and child.name in ("thumb.jpg", "thumb.png"):
                current_thumbnail = "/thumbnails/" + quote(child.relative_to(media_root).as_posix(), safe="/")
                break
        folders, videos = [], []
        folder_video_ids = {}
        for entry in entries:
            if entry.is_dir():
                visible, thumbnail = False, ""
                direct_video_ids = []
                for child in entry.iterdir():
                    if child.is_dir() or (child.is_file() and child.suffix.lower() == ".mp4"):
                        visible = True
                    if child.is_file() and child.suffix.lower() == ".mp4":
                        direct_video_ids.append(child.relative_to(media_root).as_posix())
                    if child.is_file() and child.name in ("thumb.jpg", "thumb.png") and not thumbnail:
                        thumbnail = "/thumbnails/" + quote(child.relative_to(media_root).as_posix(), safe="/")
                folder_path = entry.relative_to(media_root).as_posix()
                folders.append({"type": "folder", "name": entry.name if visible else entry.name + " (vazio)",
                                "path": folder_path, "empty": not visible, "thumbnail": thumbnail})
                folder_video_ids[folder_path] = direct_video_ids
            elif entry.is_file() and entry.suffix.lower() == ".mp4":
                media_id = entry.relative_to(media_root).as_posix()
                videos.append({"type": "video", "id": entry.stem, "title": entry.stem,
                               "media_id": media_id, "path": "/videos/" + quote(media_id, safe="/"),
                               "format": "mp4", "thumbnail": current_thumbnail})
        if device_id is not None:
            rows = []
            media_ids = [video["media_id"] for video in videos]
            for direct_video_ids in folder_video_ids.values():
                media_ids.extend(direct_video_ids)
            with closing(self.get_connection()) as connection:
                for start in range(0, len(media_ids), 900):
                    batch = media_ids[start:start + 900]
                    placeholders = ",".join("?" for unused_media_id in batch)
                    rows.extend(connection.execute(
                        "SELECT device_id, media_id, position_seconds, duration_seconds, completed, updated_at "
                        f"FROM playback_progress WHERE device_id = ? AND media_id IN ({placeholders})",
                        (device_id, *batch)).fetchall())
            saved = {row[1]: row_to_progress(row) for row in rows}
            for video in videos:
                progress = saved.get(video["media_id"], default_progress(device_id, video["media_id"]))
                video["progress"] = {key: progress[key] for key in
                                     ("position_seconds", "duration_seconds", "percent", "completed", "updated_at")}
            for folder in folders:
                direct_video_ids = folder_video_ids[folder["path"]]
                completed = bool(direct_video_ids) and all(
                    saved.get(media_id, default_progress(device_id, media_id))["completed"]
                    for media_id in direct_video_ids
                )
                folder["progress"] = {
                    "completed": completed,
                    "percent": 100 if completed else 0,
                    "video_count": len(direct_video_ids),
                }
        folders.sort(key=lambda item: item["name"].lower())
        videos.sort(key=lambda item: item["title"].lower())
        self.send_json(200, folders + videos)

    def handle_get_progress(self, parsed):
        query = parse_qs(parsed.query, keep_blank_values=True)
        try:
            device_id = self.validate_identifier(query.get("device_id", [None])[0],
                                                 "device_id", MAX_DEVICE_ID_LENGTH)
            media_id = self.resolve_media_id(query.get("media_id", [None])[0])
        except FileNotFoundError:
            self.send_json_error(404, "Vídeo não encontrado")
            return
        except ValueError as error:
            self.send_json_error(400, str(error))
            return
        with closing(self.get_connection()) as connection:
            row = connection.execute(
                "SELECT device_id, media_id, position_seconds, duration_seconds, completed, updated_at "
                "FROM playback_progress WHERE device_id = ? AND media_id = ?",
                (device_id, media_id)).fetchone()
        self.send_json(200, row_to_progress(row) if row else default_progress(device_id, media_id))

    def handle_save_progress(self):
        try:
            content_length = int(self.headers.get("Content-Length"))
        except (TypeError, ValueError):
            self.send_json_error(400, "Content-Length inválido")
            return
        if content_length < 0 or content_length > MAX_REQUEST_BODY:
            self.send_json_error(413, "Corpo da requisição muito grande")
            return
        try:
            data = json.loads(self.rfile.read(content_length).decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError):
            self.send_json_error(400, "JSON inválido")
            return
        if not isinstance(data, dict):
            self.send_json_error(400, "JSON deve ser um objeto")
            return
        try:
            device_id = self.validate_identifier(data.get("device_id"), "device_id", MAX_DEVICE_ID_LENGTH)
            media_id = self.resolve_media_id(data.get("media_id"))
            if "position_seconds" not in data or "duration_seconds" not in data:
                raise ValueError("position_seconds e duration_seconds são obrigatórios")
            position = self.parse_number(data["position_seconds"], "position_seconds")
            duration = self.parse_number(data["duration_seconds"], "duration_seconds")
            explicit = data.get("completed", False)
            if not isinstance(explicit, bool):
                raise ValueError("completed deve ser booleano")
        except FileNotFoundError:
            self.send_json_error(404, "Vídeo não encontrado")
            return
        except ValueError as error:
            self.send_json_error(400, str(error))
            return
        if duration > 0:
            position = min(position, duration)
        updated_at = utc_timestamp()
        with closing(self.get_connection()) as connection:
            connection.execute("BEGIN IMMEDIATE")
            existing = connection.execute(
                "SELECT duration_seconds FROM playback_progress WHERE device_id = ? AND media_id = ?",
                (device_id, media_id)).fetchone()
            if duration <= 0 and existing is not None and existing[0] > 0:
                duration = existing[0]
                position = min(position, duration)
            completed = is_completed(position, duration, explicit)
            connection.execute("""
                INSERT INTO playback_progress
                    (device_id, media_id, position_seconds, duration_seconds, completed, updated_at)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT(device_id, media_id) DO UPDATE SET
                    position_seconds = excluded.position_seconds,
                    duration_seconds = excluded.duration_seconds,
                    completed = excluded.completed,
                    updated_at = excluded.updated_at
            """, (device_id, media_id, position, duration, int(completed), updated_at))
            row = connection.execute(
                "SELECT device_id, media_id, position_seconds, duration_seconds, completed, updated_at "
                "FROM playback_progress WHERE device_id = ? AND media_id = ?",
                (device_id, media_id)).fetchone()
            connection.commit()
        self.send_json(200, row_to_progress(row))

    def handle_toggle_folder_progress(self):
        try:
            content_length = int(self.headers.get("Content-Length"))
        except (TypeError, ValueError):
            self.send_json_error(400, "Content-Length inválido")
            return
        if content_length < 0 or content_length > MAX_REQUEST_BODY:
            self.send_json_error(413, "Corpo da requisição muito grande")
            return
        try:
            data = json.loads(self.rfile.read(content_length).decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError):
            self.send_json_error(400, "JSON inválido")
            return
        if not isinstance(data, dict):
            self.send_json_error(400, "JSON deve ser um objeto")
            return
        try:
            device_id = self.validate_identifier(data.get("device_id"), "device_id", MAX_DEVICE_ID_LENGTH)
            folder_path, folder = self.resolve_folder_path(data.get("path"))
        except FileNotFoundError:
            self.send_json_error(404, "Pasta não encontrada")
            return
        except ValueError as error:
            self.send_json_error(400, str(error))
            return

        media_ids = sorted(
            child.relative_to(Path(self.media_directory).resolve()).as_posix()
            for child in folder.iterdir()
            if child.is_file() and child.suffix.lower() == ".mp4"
        )
        if not media_ids:
            self.send_json(200, {"path": folder_path, "video_count": 0,
                                 "completed": False, "updated_videos": 0})
            return

        updated_at = utc_timestamp()
        with closing(self.get_connection()) as connection:
            connection.execute("BEGIN IMMEDIATE")
            rows = []
            for start in range(0, len(media_ids), 900):
                batch = media_ids[start:start + 900]
                placeholders = ",".join("?" for unused_media_id in batch)
                rows.extend(connection.execute(
                    "SELECT media_id, duration_seconds, completed FROM playback_progress "
                    f"WHERE device_id = ? AND media_id IN ({placeholders})",
                    (device_id, *batch)).fetchall())
            saved = {row[0]: row for row in rows}
            completed = not all(media_id in saved and bool(saved[media_id][2])
                                for media_id in media_ids)
            values = []
            for media_id in media_ids:
                duration = saved[media_id][1] if media_id in saved else 0
                position = duration if completed and duration > 0 else 0
                values.append((device_id, media_id, position, duration, int(completed), updated_at))
            connection.executemany("""
                INSERT INTO playback_progress
                    (device_id, media_id, position_seconds, duration_seconds, completed, updated_at)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT(device_id, media_id) DO UPDATE SET
                    position_seconds = excluded.position_seconds,
                    duration_seconds = excluded.duration_seconds,
                    completed = excluded.completed,
                    updated_at = excluded.updated_at
            """, values)
            connection.commit()

        self.send_json(200, {"path": folder_path, "video_count": len(media_ids),
                             "completed": completed, "updated_videos": len(media_ids)})

    def handle_status(self):
        self.send_json(200, {"service": "roku-media-server", "version": 1, "name": "PC"})


def create_server(host="0.0.0.0", port=8080, handler_class=MediaServerHandler):
    initialize_database(handler_class.database_path)
    return ThreadingHTTPServer((host, port), handler_class)


def main():
    server = create_server()
    discovery = DiscoveryResponder(http_port=server.server_address[1])
    discovery.start()
    print("Server running at http://localhost:8080")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
        discovery.stop()
        discovery.join(timeout=2)


if __name__ == "__main__":
    main()

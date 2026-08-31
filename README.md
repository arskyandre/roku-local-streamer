# Roku Local Streamer

A local-network media streaming system for watching videos stored on a PC through Roku and Android clients.

The project started from a simple personal problem: my desktop PC and TV are in different rooms, and I wanted an easy way to watch locally stored media — especially anime and Rocket League clips — without manually transferring files or relying on an external streaming service.

It grew into a complete client-server application with automatic server discovery, media browsing, HTTP streaming, thumbnails, and synchronized playback progress.

<p align="center">
  <img src="docs/images/roku-current-screen.jpg" alt="Roku client displaying the Kaiji Season 2 episode library">
</p>

## Features

- Automatic server discovery on the local network using UDP
- Roku client built with BrightScript and SceneGraph
- Android client
- JSON API for browsing the media library
- Recursive folder navigation
- Folder and video thumbnails
- MP4 streaming over HTTP
- HTTP byte-range support (`206 Partial Content`) for seeking and efficient playback
- Per-device playback progress synchronization
- Resume playback from the previously saved position
- SQLite persistence for playback state
- Folder and video completion tracking
- Threaded HTTP server
- Protection against path traversal outside the configured media directory

## How it works

The Python server runs on the computer that stores the media library.

Clients discover the server automatically by sending a UDP broadcast on the local network. The server responds with its HTTP address, so the client normally does not need a manually configured IP address.

After discovery, the clients communicate with the server through HTTP and JSON APIs to browse the media library, retrieve playback information, and update progress.

Videos themselves are streamed directly over HTTP. The server supports byte-range requests, which allows the player to seek through large files without downloading the entire video first.

## Server

The backend is implemented in Python and is responsible for:

- UDP discovery
- HTTP request handling
- JSON API routing
- Media file resolution
- MP4 streaming
- Thumbnail serving
- SQLite persistence

The server reads media from `rokuAnimeServer/media/` and stores playback state in `rokuAnimeServer/playback_progress.db`. These paths are derived from the server's location and are not currently configurable through command-line arguments or environment variables.

By default, the server uses:

- UDP port `8765` for discovery
- HTTP port `8080` for the API and media streaming

The server can be started with:

```bash
python server.py
```

Place video files under `rokuAnimeServer/media/` before connecting a client. The database is created automatically on the first start. To remove progress records for media files that no longer exist, run:

```bash
python cleanup_progress.py
```

## API

The main endpoints are:

```text
GET  /api/status
GET  /api/library
GET  /api/progress

POST /api/progress
POST /api/progress/folder-toggle

GET  /videos/<path>
GET  /thumbnails/<path>
```

### Media library

```text
GET /api/library?path=<relative-path>&device_id=<device-id>
```

Returns the folders and MP4 files available directly under the requested path. Clients navigate into returned folders by making another request with that folder's relative path.

When a device ID is provided, the response also includes playback progress information.

### Playback progress

```text
GET /api/progress?device_id=<id>&media_id=<relative-mp4>
```

Playback progress can be updated with:

```text
POST /api/progress
```

Example request:

```json
{
  "device_id": "living-room-roku",
  "media_id": "series/episode01.mp4",
  "position_seconds": 823,
  "duration_seconds": 1440,
  "completed": false
}
```

The server stores playback state in SQLite and associates it with both the device and media file.

This allows different clients to resume videos from their previously saved positions.

## HTTP streaming

Video files are served directly from the host computer.

The server supports HTTP byte ranges, for example:

```http
Range: bytes=1048576-
```

A valid partial request is answered with:

```http
HTTP/1.1 206 Partial Content
```

This lets Roku and Android players seek through videos efficiently instead of transferring the whole file.

## Roku client

The Roku application is built with BrightScript and SceneGraph.

It supports:

- automatic server discovery
- folder-based library browsing
- folder and video thumbnails when `thumb.jpg` or `thumb.png` is present in the corresponding media folder
- video playback
- resume from saved progress
- periodic playback progress synchronization
- completion tracking

The application is intended to be sideloaded onto a Roku device through Roku Developer Mode.

## Android client

The Android client provides access to the same local media server and API from an Android device.

It shares the same basic server discovery, library browsing, streaming, and playback progress concepts used by the Roku application.

<p align="center">
  <img src="docs/images/android-client.png" alt="Android client displaying the Kaiji Season 2 episode library" width="360">
</p>

## Project structure

```text
roku-local-streamer/
├── rokuAnimeServer/
├── rokuBrowserApp/
├── androidBrowserApp/
└── .gitignore
```

- `rokuAnimeServer/` — Python backend
- `rokuBrowserApp/` — Roku client
- `androidBrowserApp/` — Android client

## Security

The media server is designed for use inside a trusted local network.

Resolved media paths are validated to prevent access outside the configured media directory, including attempts using `..` path traversal.

The repository should not contain:

- personal media files
- the local playback database
- secrets or credentials
- machine-specific private data

## Technologies

- Python
- BrightScript
- Roku SceneGraph
- Kotlin
- HTTP
- UDP
- JSON
- SQLite

## Motivation

This project was built because I wanted something I would actually use.

Instead of moving files between devices or depending on a third-party media service, I wanted the TV to simply find my computer on the local network, browse its media library, and start playing.

The project is now part of my regular home setup and is used frequently for watching locally stored media and gameplay clips.

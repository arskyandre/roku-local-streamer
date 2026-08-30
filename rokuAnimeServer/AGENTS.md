# Repository Guidelines

## Project Structure & Module Organization

`server.py` is the complete backend entry point. It owns UDP discovery, the threaded HTTP server, request routing, media-file resolution, JSON responses, MP4 streaming, and SQLite persistence. Media is served from `media/`; playback state is stored in `playback_progress.db` and should remain local. The adjacent Roku client is in `E:\rokuAnimeProject\rokuBrowserApp`: `MainScene.brs` controls navigation/playback, while `*Task.brs` files isolate discovery, library, and progress requests.

## Server Runtime & Request Flow

Run `python server.py` from the server directory. `main()` binds HTTP to `0.0.0.0:8080`, initializes SQLite, and starts `DiscoveryResponder` on UDP `8765`. The Roku client broadcasts `ROKU_ANIME_DISCOVER|1`; the response is compact JSON containing `service`, `version`, `name`, and `base_url`. Preserve this discovery contract when changing ports or startup behavior.

`MediaServerHandler` dispatches by method and path. All API responses are UTF-8 JSON, normally `{ "error": "..." }` for failures. The API contract is:

- `GET /api/status` returns service metadata.
- `GET /api/library?path=<relative>&device_id=<id>` lists folders and `.mp4` files. Returned videos include `media_id`, `/videos/...` `path`, optional `/thumbnails/...` URL, and progress fields when `device_id` is supplied.
- `GET /api/progress?device_id=<id>&media_id=<relative mp4>` returns saved position, duration, percentage, completion, and timestamp, or a zeroed default.
- `POST /api/progress` accepts `device_id`, `media_id`, `position_seconds`, `duration_seconds`, and optional boolean `completed`; it upserts the `(device_id, media_id)` SQLite row.
- `POST /api/progress/folder-toggle` accepts `device_id` and folder `path`, toggling completion for direct MP4 children.
- `GET /videos/<relative mp4>` streams `video/mp4` and supports single HTTP byte ranges (`206`/`416`); `GET /thumbnails/<relative thumb.jpg|thumb.png>` serves images.

Validate identifiers and keep resolved paths under `MEDIA_DIRECTORY`. Do not bypass the `.mp4`/thumbnail checks or the `..` traversal protections. Progress is marked complete at 95%, or within 30 seconds of the end for videos at least 60 seconds long.

## Browser/Roku API Calling Conventions

The client builds URLs from the discovered `base_url`. `VideoListTask` uses `GET /api/library`; `VideoProgressTask` and `FolderProgressTask` use asynchronous JSON POSTs with `Content-Type: application/json` and wait up to 10 seconds. `MainScene` supplies a stable device ID, queues and coalesces progress writes per media item, resumes playback from saved position, and saves on pauses, periodic playback updates, completion, or close. Keep response field names and URL paths stable, since `MainScene.brs` maps them directly into `ContentNode` fields.

## Build, Test, and Development Commands

```powershell
python server.py                         # start HTTP and UDP services
python -m py_compile server.py           # syntax check
python -m pytest                         # run tests, when present
```

For manual checks, query `/api/status`, then `/api/library`; test video playback with a client that sends `Range: bytes=...`.

## Coding Style & Testing Guidelines

Use four-space indentation, `snake_case` functions, `PascalCase` classes, and `UPPER_SNAKE_CASE` constants. Keep handlers small and preserve existing Portuguese error text unless clients are updated. Add tests for every changed route, including invalid JSON, missing identifiers, traversal attempts, nonexistent media, range requests, and progress completion thresholds. Name tests `test_<behavior>` under `tests/`.

## Commit & Pull Request Guidelines

Use short imperative commits such as `Fix progress range validation`. PRs must describe changed endpoints or client fields, include validation commands and API examples, and call out any discovery, streaming, SQLite-schema, or Roku UI compatibility impact.

## Security & Configuration Tips

Never commit secrets, personal data, `playback_progress.db`, or production media. Review path handling, request-size limits, CORS/network exposure, and changes to unauthenticated LAN access before merging.
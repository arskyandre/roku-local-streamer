"""Remove playback-progress rows for videos that no longer exist.

Run this file manually from any working directory:

    python cleanup_progress.py

Use ``--dry-run`` to preview what would be removed without changing the database.
"""

import argparse
import sqlite3
from contextlib import closing
from pathlib import Path, PurePosixPath

from server import DATABASE_PATH, MEDIA_DIRECTORY, initialize_database


def media_file_exists(media_directory, media_id):
    """Return True only when media_id safely identifies an existing MP4."""
    if not isinstance(media_id, str) or not media_id or "\\" in media_id:
        return False

    posix_path = PurePosixPath(media_id)
    if media_id.startswith("/") or posix_path.as_posix() != media_id:
        return False
    if not posix_path.parts or any(part in ("", ".", "..") for part in posix_path.parts):
        return False

    media_root = Path(media_directory).resolve()
    target = media_root.joinpath(*posix_path.parts).resolve()
    if target == media_root or media_root not in target.parents:
        return False
    return target.suffix.lower() == ".mp4" and target.is_file()


def cleanup_progress_records(media_directory=MEDIA_DIRECTORY,
                             database_path=DATABASE_PATH, dry_run=False):
    """Find stale progress rows and optionally delete them atomically."""
    media_directory = Path(media_directory)
    database_path = Path(database_path)
    initialize_database(database_path)

    with closing(sqlite3.connect(database_path, timeout=10)) as connection:
        connection.execute("PRAGMA busy_timeout = 10000")
        rows = connection.execute(
            "SELECT device_id, media_id FROM playback_progress"
        ).fetchall()

        stale_rows = [
            (device_id, media_id)
            for device_id, media_id in rows
            if not media_file_exists(media_directory, media_id)
        ]

        if stale_rows and not dry_run:
            connection.executemany(
                "DELETE FROM playback_progress WHERE device_id = ? AND media_id = ?",
                stale_rows,
            )
            connection.commit()

    return {
        "checked_records": len(rows),
        "stale_records": len(stale_rows),
        "deleted_records": 0 if dry_run else len(stale_rows),
        "stale_media_ids": sorted({media_id for _, media_id in stale_rows}),
    }


def main():
    parser = argparse.ArgumentParser(
        description="Remove do SQLite o progresso de vídeos que não existem mais."
    )
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="Mostra o que seria removido, sem alterar o banco de dados.",
    )
    args = parser.parse_args()

    result = cleanup_progress_records(dry_run=args.dry_run)
    action = "encontrados" if args.dry_run else "removidos"
    print(f"Registros verificados: {result['checked_records']}")
    print(f"Registros obsoletos {action}: {result['stale_records']}")
    if result["stale_media_ids"]:
        print("Vídeos ausentes:")
        for media_id in result["stale_media_ids"]:
            print(f"  - {media_id}")


if __name__ == "__main__":
    main()

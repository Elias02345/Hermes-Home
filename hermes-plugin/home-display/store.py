"""Paired devices and one-time pairing codes. Lives in the Hermes plugin data dir (sacred path)."""

from __future__ import annotations

import hashlib
import secrets
import sqlite3
import time

CODE_TTL = 300
MAX_FAILURES = 5
_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"


class Store:
    def __init__(self, conn: sqlite3.Connection):
        self._c = conn
        with conn:
            conn.execute("CREATE TABLE IF NOT EXISTS devices (id TEXT PRIMARY KEY, name TEXT, room TEXT, "
                         "public_key TEXT NOT NULL, created REAL NOT NULL, revoked REAL)")
            conn.execute("CREATE TABLE IF NOT EXISTS codes (hash TEXT PRIMARY KEY, expires REAL NOT NULL, "
                         "failures INTEGER NOT NULL DEFAULT 0)")
            # link: chat whose conversation this voice continues; admin: may run Hermes commands by voice
            conn.execute("CREATE TABLE IF NOT EXISTS people (id TEXT PRIMARY KEY, name TEXT NOT NULL, link TEXT, "
                         "admin INTEGER, seen REAL)")

    @classmethod
    def open(cls) -> "Store":
        from plugins.plugin_storage import plugin_db
        return cls(plugin_db("home-display"))

    @staticmethod
    def _hash(code: str) -> str:
        return hashlib.sha256(code.strip().upper().replace("-", "").encode()).hexdigest()

    def new_code(self) -> str:
        code = "".join(secrets.choice(_ALPHABET) for _ in range(8))
        with self._c:
            self._c.execute("DELETE FROM codes")
            self._c.execute("INSERT INTO codes (hash, expires) VALUES (?, ?)",
                            (self._hash(code), time.time() + CODE_TTL))
        return f"{code[:4]}-{code[4:]}"

    def redeem(self, code: str) -> bool:
        """Single use. Wrong guesses burn the open code, so it cannot be brute forced."""
        with self._c:
            self._c.execute("DELETE FROM codes WHERE expires < ?", (time.time(),))
            if self._c.execute("DELETE FROM codes WHERE hash = ?", (self._hash(code),)).rowcount:
                return True
            self._c.execute("UPDATE codes SET failures = failures + 1")
            self._c.execute("DELETE FROM codes WHERE failures >= ?", (MAX_FAILURES,))
        return False

    def add_device(self, device_id: str, name: str, room: str, public_key: str) -> None:
        with self._c:
            self._c.execute("INSERT INTO devices (id, name, room, public_key, created) VALUES (?, ?, ?, ?, ?) "
                            "ON CONFLICT(id) DO UPDATE SET name=excluded.name, room=excluded.room, revoked=NULL",
                            (device_id, name, room, public_key, time.time()))

    def device(self, device_id: str) -> dict | None:
        r = self._c.execute("SELECT id, name, room, public_key FROM devices WHERE id = ? AND revoked IS NULL",
                            (device_id,)).fetchone()
        return dict(zip(("id", "name", "room", "public_key"), r)) if r else None

    def devices(self) -> list[dict]:
        rows = self._c.execute("SELECT id, name, room, created, revoked FROM devices ORDER BY created").fetchall()
        return [dict(zip(("id", "name", "room", "created", "revoked"), r)) for r in rows]

    def update(self, device_id: str, name: str, room: str) -> bool:
        with self._c:
            return bool(self._c.execute("UPDATE devices SET name = ?, room = ? WHERE id = ? AND revoked IS NULL",
                                        (name, room, device_id)).rowcount)

    def seen(self, person: str, name: str) -> None:
        with self._c:
            self._c.execute("INSERT INTO people (id, name, seen) VALUES (?, ?, ?) "
                            "ON CONFLICT(id) DO UPDATE SET name=excluded.name, seen=excluded.seen", (person, name, time.time()))

    def person(self, person: str) -> dict | None:
        r = self._c.execute("SELECT id, name, link, admin, seen FROM people WHERE id = ?", (person,)).fetchone()
        return dict(zip(("id", "name", "link", "admin", "seen"), r)) if r else None

    def people(self) -> list[dict]:
        rows = self._c.execute("SELECT id, name, link, admin, seen FROM people ORDER BY name").fetchall()
        return [dict(zip(("id", "name", "link", "admin", "seen"), r)) for r in rows]

    def set_person(self, person: str, link: str | None, admin: bool | None) -> bool:
        with self._c:
            return bool(self._c.execute("UPDATE people SET link = ?, admin = ? WHERE id = ?",
                                        (link or None, None if admin is None else int(admin), person)).rowcount)

    def forget_person(self, person: str) -> bool:
        with self._c:
            return bool(self._c.execute("DELETE FROM people WHERE id = ?", (person,)).rowcount)

    def revoke(self, device_id: str) -> bool:
        with self._c:
            return bool(self._c.execute("UPDATE devices SET revoked = ? WHERE id = ? AND revoked IS NULL",
                                        (time.time(), device_id)).rowcount)

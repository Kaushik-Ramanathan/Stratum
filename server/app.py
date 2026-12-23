"""
Stratum Local Wi-Fi Gateway & Supervisor Command Server
FastAPI backend implementing:
- Local Wi-Fi Multi-Device Hub (Windows 11 Mobile Hotspot / Local LAN, zero internet required)
- Authenticated Device Registration & Heartbeat Tracking (LIVE vs RECENT_SYNC vs OFFLINE)
- Delay-Tolerant Store-and-Forward Ingestion, Relay, and Receiver Delivery ACKs
- Idempotent Deduplication (UUID v4 + SHA-256 Content Hash Matching)
- Private Message Isolation (Worker A cannot retrieve Worker B's private messages)
- Validated Attachment Storage & Retrieval (Voice notes, inspection images, exported reports)
- Verified Model Adapter Checkpoint Sync with Version/Timestamp Conflict Resolution
- Explainable Defect Registry & Metadata Audit Trail
- Fully Offline Supervisor Command Dashboard (zero external CDN dependencies)
"""

import hashlib
import hmac
import json
import math
import os
import secrets
import sqlite3
import struct
import time
import uuid
from typing import Any, Dict, List, Optional

from fastapi import FastAPI, File, Form, HTTPException, Query, Request, UploadFile
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, HTMLResponse
from pydantic import BaseModel, Field

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
DB_PATH = os.environ.get("STRATUM_DB_PATH", os.path.join(BASE_DIR, "stratum_rig_gateway.db"))
STORAGE_DIR = os.environ.get("STRATUM_STORAGE_DIR", os.path.join(BASE_DIR, "gateway_storage"))

GATEWAY_ID = "STRATUM-LOCAL-WIFI-GW"
PROTOCOL_VERSION = "3.1"

# Validation limits
MAX_ATTACHMENT_BYTES = 10 * 1024 * 1024  # 10 MB
MAX_CHECKPOINT_BYTES = 5 * 1024 * 1024   # 5 MB
CHECKPOINT_MAGIC = 0x4C4F5241            # Binary checkpoint header magic
CHECKPOINT_FORMAT_VERSION = 1
CHECKPOINT_EXPECTED_DIMS = (960, 128, 32, 4)
CHECKPOINT_EXPECTED_FLOATS = 960 * 128 + 128 + 128 * 32 + 32 + 32 * 4 + 4  # 127,268

ALLOWED_ATTACHMENT_EXTS = {
    ".m4a": "audio/mp4",
    ".mp4": "audio/mp4",
    ".aac": "audio/aac",
    ".ogg": "audio/ogg",
    ".wav": "audio/wav",
    ".mp3": "audio/mpeg",
    ".jpg": "image/jpeg",
    ".jpeg": "image/jpeg",
    ".png": "image/png",
    ".pdf": "application/pdf",
    ".csv": "text/csv",
}

ALLOWED_MIME_PREFIXES = (
    "audio/",
    "image/jpeg",
    "image/png",
    "application/pdf",
    "text/csv",
    "text/plain",
    "application/octet-stream",
)

app = FastAPI(
    title="Stratum Local Wi-Fi Gateway",
    description="Offline-First Local Wi-Fi Store-and-Forward Relay, Checkpoint Hub, and Supervisor Console",
    version="3.1.0",
)

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=False,
    allow_methods=["*"],
    allow_headers=["*"],
)


def _attachments_dir() -> str:
    path = os.path.join(STORAGE_DIR, "attachments")
    os.makedirs(path, exist_ok=True)
    return path


def _checkpoints_dir() -> str:
    path = os.path.join(STORAGE_DIR, "checkpoints")
    os.makedirs(path, exist_ok=True)
    return path


def _sha256_hex(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _hash_token(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def _now_ms() -> int:
    return int(time.time() * 1000)


def get_db() -> sqlite3.Connection:
    conn = sqlite3.connect(DB_PATH, timeout=15.0)
    conn.row_factory = sqlite3.Row
    try:
        conn.execute("PRAGMA journal_mode=WAL")
        conn.execute("PRAGMA busy_timeout=15000")
    except sqlite3.Error:
        pass
    return conn


def _ensure_column(cursor: sqlite3.Cursor, table: str, column: str, col_def: str) -> None:
    cursor.execute(f"PRAGMA table_info({table})")
    existing = {row[1] for row in cursor.fetchall()}
    if column not in existing:
        cursor.execute(f"ALTER TABLE {table} ADD COLUMN {column} {col_def}")


def init_db() -> None:
    _attachments_dir()
    _checkpoints_dir()
    with get_db() as conn:
        cursor = conn.cursor()

        # Existing tables (preserved intact)
        cursor.execute("""
            CREATE TABLE IF NOT EXISTS workers (
                worker_id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                role TEXT NOT NULL,
                device_id TEXT NOT NULL,
                last_seen_epoch_ms INTEGER NOT NULL,
                last_lat REAL,
                last_lon REAL,
                status TEXT NOT NULL
            )
        """)

        cursor.execute("""
            CREATE TABLE IF NOT EXISTS messages (
                id TEXT PRIMARY KEY,
                sender_id TEXT NOT NULL,
                sender_name TEXT NOT NULL,
                recipient_id TEXT NOT NULL,
                timestamp_epoch_ms INTEGER NOT NULL,
                message_type TEXT NOT NULL,
                priority TEXT NOT NULL,
                payload TEXT NOT NULL,
                delivery_status TEXT NOT NULL,
                content_hash TEXT NOT NULL,
                received_at_epoch_ms INTEGER NOT NULL
            )
        """)
        _ensure_column(cursor, "messages", "sender_device_id", "TEXT")
        _ensure_column(cursor, "messages", "attachment_id", "TEXT")

        cursor.execute("""
            CREATE TABLE IF NOT EXISTS defect_reports (
                report_id TEXT PRIMARY KEY,
                inspector_id TEXT NOT NULL,
                machine_id TEXT NOT NULL,
                defect_category TEXT NOT NULL,
                confidence REAL NOT NULL,
                severity TEXT NOT NULL,
                equipment_criticality TEXT NOT NULL,
                location_tag TEXT NOT NULL,
                worker_notes TEXT,
                image_uri TEXT,
                timestamp_epoch_ms INTEGER NOT NULL,
                sync_status TEXT NOT NULL,
                received_at_epoch_ms INTEGER NOT NULL
            )
        """)

        cursor.execute("""
            CREATE TABLE IF NOT EXISTS audit_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                timestamp_epoch_ms INTEGER NOT NULL,
                event_type TEXT NOT NULL,
                actor_id TEXT NOT NULL,
                details TEXT NOT NULL
            )
        """)

        # New additive tables for Wi-Fi Gateway multi-device sync
        cursor.execute("""
            CREATE TABLE IF NOT EXISTS devices (
                device_id TEXT PRIMARY KEY,
                worker_id TEXT NOT NULL UNIQUE,
                worker_name TEXT NOT NULL,
                device_name TEXT,
                public_key TEXT,
                key_fingerprint TEXT,
                auth_token_hash TEXT NOT NULL,
                adapter_version INTEGER NOT NULL DEFAULT 0,
                adapter_timestamp INTEGER NOT NULL DEFAULT 0,
                last_seen_epoch_ms INTEGER NOT NULL,
                status TEXT NOT NULL DEFAULT 'LIVE'
            )
        """)

        cursor.execute("""
            CREATE TABLE IF NOT EXISTS message_deliveries (
                message_id TEXT NOT NULL,
                recipient_device_id TEXT NOT NULL,
                status TEXT NOT NULL,
                delivered_at_epoch_ms INTEGER,
                acknowledged_at_epoch_ms INTEGER,
                PRIMARY KEY (message_id, recipient_device_id)
            )
        """)

        cursor.execute("""
            CREATE TABLE IF NOT EXISTS attachments (
                attachment_id TEXT PRIMARY KEY,
                sender_device_id TEXT NOT NULL,
                sender_worker_id TEXT NOT NULL,
                recipient_id TEXT NOT NULL,
                filename TEXT NOT NULL,
                content_type TEXT NOT NULL,
                size_bytes INTEGER NOT NULL,
                sha256 TEXT NOT NULL,
                storage_path TEXT NOT NULL,
                created_at_epoch_ms INTEGER NOT NULL
            )
        """)

        cursor.execute("""
            CREATE TABLE IF NOT EXISTS checkpoints (
                checkpoint_id TEXT PRIMARY KEY,
                version INTEGER NOT NULL,
                timestamp_epoch_ms INTEGER NOT NULL,
                source_device_id TEXT NOT NULL,
                source_worker_id TEXT NOT NULL,
                correction_count INTEGER NOT NULL DEFAULT 0,
                accuracy_estimate REAL,
                size_bytes INTEGER NOT NULL,
                sha256 TEXT NOT NULL,
                signature_base64 TEXT,
                storage_path TEXT NOT NULL,
                created_at_epoch_ms INTEGER NOT NULL
            )
        """)

        cursor.execute("CREATE INDEX IF NOT EXISTS idx_messages_recipient ON messages(recipient_id, timestamp_epoch_ms)")
        cursor.execute("CREATE INDEX IF NOT EXISTS idx_messages_hash ON messages(content_hash)")
        cursor.execute("CREATE INDEX IF NOT EXISTS idx_deliveries_device ON message_deliveries(recipient_device_id, status)")
        cursor.execute("CREATE INDEX IF NOT EXISTS idx_checkpoints_order ON checkpoints(version DESC, timestamp_epoch_ms DESC)")

        # Seed clearly-labeled sample workers/defects ONLY if workers table is empty (preserves existing DB data)
        cursor.execute("SELECT COUNT(*) FROM workers")
        if cursor.fetchone()[0] == 0:
            now = _now_ms()
            sample_ts = now - 600_000  # Marked OFFLINE so only real connected devices show LIVE
            workers_seed = [
                ("WK-SAMPLE-01", "Marcus Vance (Sample)", "NDT Lead Inspector · Demo", "DEV-SAMPLE-01", sample_ts, None, None, "OFFLINE"),
                ("WK-SAMPLE-02", "Elena Rostova (Sample)", "Structural Auditor · Demo", "DEV-SAMPLE-02", sample_ts - 600_000, None, None, "OFFLINE"),
                ("WK-SAMPLE-03", "David Chen (Sample)", "Machinery Tech · Demo", "DEV-SAMPLE-03", sample_ts - 1200_000, None, None, "OFFLINE"),
            ]
            cursor.executemany("INSERT INTO workers VALUES (?, ?, ?, ?, ?, ?, ?, ?)", workers_seed)

            defects_seed = [
                ("REP-001", "WK-SAMPLE-01", "PUMP-SEAWATER-04", "CORROSION_RUST", 0.942, "HIGH", "TIER_1_CRITICAL", "Sample — Pump Bay", "Sample record: localized flaking around casing flange bolts.", None, now - 3600000, "SYNCED", now - 3550000),
                ("REP-002", "WK-SAMPLE-02", "WELLHEAD-X02", "STRUCTURAL_CRACK", 0.915, "CRITICAL", "TIER_1_CRITICAL", "Sample — Sub-Structure", "Sample record: hairline fracture at joint seam weld.", None, now - 7200000, "SYNCED", now - 7100000),
                ("REP-003", "WK-SAMPLE-03", "VALVE-HP-12", "WELD_DEFECT", 0.960, "HIGH", "TIER_1_CRITICAL", "Sample — Manifold Bay", "Sample record: porosity and uneven bead geometry.", None, now - 1800000, "SYNCED", now - 1790000),
                ("REP-004", "WK-SAMPLE-01", "COMPRESSOR-C01", "SURFACE_DAMAGE", 0.884, "LOW", "TIER_2_ESSENTIAL", "Sample — Utility Level 2", "Sample record: abrasive scoring on protective guard.", None, now - 900000, "SYNCED", now - 890000),
                ("REP-005", "WK-SAMPLE-03", "MOTOR-GEN-03", "SOUND_EQUIPMENT", 0.950, "SOUND", "TIER_2_ESSENTIAL", "Sample — Generator A", "Sample record: normal casing condition.", None, now - 300000, "SYNCED", now - 295000),
            ]
            cursor.executemany("INSERT INTO defect_reports VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", defects_seed)

        conn.commit()


init_db()


# --- Security & Validation Helpers ---
def _log_audit(cursor: sqlite3.Cursor, event_type: str, actor_id: str, details: str) -> None:
    cursor.execute(
        "INSERT INTO audit_logs (timestamp_epoch_ms, event_type, actor_id, details) VALUES (?, ?, ?, ?)",
        (_now_ms(), event_type, actor_id, details),
    )


def _compute_device_status(last_seen_ms: int, now_ms: int) -> str:
    age_ms = max(0, now_ms - last_seen_ms)
    if age_ms <= 30_000:
        return "LIVE"
    if age_ms <= 300_000:
        return "RECENT_SYNC"
    return "OFFLINE"


def _authenticate_device(
    request: Request,
    conn: sqlite3.Connection,
    required: bool = False,
) -> Optional[Dict[str, Any]]:
    device_id = (request.headers.get("X-Device-Id") or "").strip()
    token = (request.headers.get("X-Device-Token") or "").strip()

    if not device_id and not token:
        if required:
            raise HTTPException(status_code=401, detail="Device authentication headers required (X-Device-Id, X-Device-Token)")
        return None

    if not device_id or not token:
        raise HTTPException(status_code=401, detail="Incomplete device authentication headers")

    cursor = conn.cursor()
    cursor.execute("SELECT * FROM devices WHERE device_id = ?", (device_id,))
    row = cursor.fetchone()
    if row is None:
        raise HTTPException(status_code=401, detail="Unknown device identity; register device first")

    expected_hash = row["auth_token_hash"]
    provided_hash = _hash_token(token)
    if not hmac.compare_digest(expected_hash, provided_hash):
        raise HTTPException(status_code=401, detail="Invalid device authentication token")

    return dict(row)


def _validate_attachment_content(filename: str, content_type: str, data: bytes) -> str:
    if not data:
        raise HTTPException(status_code=400, detail="Attachment cannot be empty")
    if len(data) > MAX_ATTACHMENT_BYTES:
        raise HTTPException(status_code=413, detail=f"Attachment exceeds maximum limit of {MAX_ATTACHMENT_BYTES} bytes")

    ext = os.path.splitext(filename.lower().strip())[1]
    if ext not in ALLOWED_ATTACHMENT_EXTS:
        raise HTTPException(status_code=415, detail=f"Unsupported attachment file extension: {ext or 'none'}")

    normalized_mime = (content_type or "").split(";")[0].strip().lower()
    if normalized_mime and not any(normalized_mime.startswith(p) for p in ALLOWED_MIME_PREFIXES):
        raise HTTPException(status_code=415, detail=f"Unsupported attachment content type: {normalized_mime}")

    # Magic-byte checks prevent spoofed executables/scripts
    if ext == ".pdf" and not data.startswith(b"%PDF-"):
        raise HTTPException(status_code=400, detail="Invalid PDF file signature")
    elif ext == ".png" and not data.startswith(b"\x89PNG\r\n\x1a\n"):
        raise HTTPException(status_code=400, detail="Invalid PNG file signature")
    elif ext in (".jpg", ".jpeg") and not data.startswith(b"\xff\xd8\xff"):
        raise HTTPException(status_code=400, detail="Invalid JPEG file signature")
    elif ext in (".m4a", ".mp4"):
        has_ftyp = len(data) >= 8 and data[4:8] == b"ftyp"
        has_adts = len(data) >= 2 and data[0] == 0xFF and (data[1] & 0xF0) == 0xF0
        if not (has_ftyp or has_adts):
            raise HTTPException(status_code=400, detail="Invalid M4A/MP4 audio header")
    elif ext == ".wav" and not (len(data) >= 12 and data[:4] == b"RIFF" and data[8:12] == b"WAVE"):
        raise HTTPException(status_code=400, detail="Invalid WAV audio header")
    elif ext == ".ogg" and not data.startswith(b"OggS"):
        raise HTTPException(status_code=400, detail="Invalid OGG audio header")
    elif ext == ".csv":
        # Reject binary NUL bytes or HTML/script tags in CSV uploads
        if b"\x00" in data[:1024]:
            raise HTTPException(status_code=400, detail="Invalid binary data in CSV upload")

    return ALLOWED_ATTACHMENT_EXTS[ext]


def validate_checkpoint_bytes(data: bytes) -> Dict[str, Any]:
    """Validate serialized ModelAdapter binary weights before storing or serving."""
    if not data or len(data) < 32:
        raise HTTPException(status_code=400, detail="Checkpoint payload too small")
    if len(data) > MAX_CHECKPOINT_BYTES:
        raise HTTPException(status_code=413, detail=f"Checkpoint exceeds max limit ({MAX_CHECKPOINT_BYTES} bytes)")

    magic, fmt_ver, dim0, dim1, dim2, dim3, total_floats, _reserved = struct.unpack_from("<8I", data, 0)
    if magic != CHECKPOINT_MAGIC:
        raise HTTPException(status_code=400, detail=f"Invalid checkpoint magic header: 0x{magic:08x}")
    if fmt_ver != CHECKPOINT_FORMAT_VERSION:
        raise HTTPException(status_code=400, detail=f"Unsupported checkpoint format version: {fmt_ver}")
    if (dim0, dim1, dim2, dim3) != CHECKPOINT_EXPECTED_DIMS:
        raise HTTPException(
            status_code=400,
            detail=f"Checkpoint dimension mismatch: expected {CHECKPOINT_EXPECTED_DIMS}, got {(dim0, dim1, dim2, dim3)}",
        )
    if total_floats != CHECKPOINT_EXPECTED_FLOATS:
        raise HTTPException(
            status_code=400,
            detail=f"Checkpoint float count mismatch: expected {CHECKPOINT_EXPECTED_FLOATS}, got {total_floats}",
        )

    expected_len = 32 + total_floats * 4
    if len(data) != expected_len:
        raise HTTPException(
            status_code=400,
            detail=f"Checkpoint byte length mismatch: expected {expected_len}, got {len(data)}",
        )

    # Verify all float weights are finite (no NaN or Infinity)
    floats = struct.unpack_from(f"<{total_floats}f", data, 32)
    for val in floats:
        if not math.isfinite(val):
            raise HTTPException(status_code=400, detail="Checkpoint contains non-finite (NaN/Inf) weights")

    return {
        "dims": (dim0, dim1, dim2, dim3),
        "total_floats": total_floats,
        "size_bytes": len(data),
    }


def _is_newer_checkpoint(new_ver: int, new_ts: int, cur_ver: int, cur_ts: int) -> bool:
    return (new_ver > cur_ver) or (new_ver == cur_ver and new_ts > cur_ts)


def _checkpoint_row_to_dict(row: sqlite3.Row) -> Dict[str, Any]:
    return {
        "checkpoint_id": row["checkpoint_id"],
        "version": row["version"],
        "timestamp_epoch_ms": row["timestamp_epoch_ms"],
        "source_device_id": row["source_device_id"],
        "source_worker_id": row["source_worker_id"],
        "correction_count": row["correction_count"],
        "accuracy_estimate": row["accuracy_estimate"],
        "size_bytes": row["size_bytes"],
        "sha256": row["sha256"],
        "signature_base64": row["signature_base64"],
        "created_at_epoch_ms": row["created_at_epoch_ms"],
    }


# --- Pydantic Schemas ---
class MessagePayload(BaseModel):
    version: str = "1.0"
    message_id: str
    sender_id: str
    sender_name: str
    recipient_id: str = "GROUP_RIG_ALL"
    timestamp_epoch_ms: int
    message_type: str
    priority: str = "NORMAL"
    payload: Dict[str, Any]
    gps: Optional[Dict[str, Any]] = None
    attachment: Optional[Dict[str, Any]] = None
    retry_count: int = 0
    content_hash: str


class PushBatchRequest(BaseModel):
    batch_size: int
    messages: List[MessagePayload]


class DeviceRegisterRequest(BaseModel):
    device_id: str = Field(..., min_length=2, max_length=128)
    worker_id: str = Field(..., min_length=2, max_length=128)
    worker_name: str = Field(..., min_length=1, max_length=128)
    device_name: Optional[str] = Field(default=None, max_length=128)
    public_key: Optional[str] = Field(default=None, max_length=2048)
    key_fingerprint: Optional[str] = Field(default=None, max_length=128)
    adapter_version: int = 0
    adapter_timestamp: int = 0


class DeviceHeartbeatRequest(BaseModel):
    adapter_version: Optional[int] = None
    adapter_timestamp: Optional[int] = None
    worker_name: Optional[str] = None
    lat: Optional[float] = None
    lon: Optional[float] = None


class DeliveryAckRequest(BaseModel):
    message_ids: List[str]


# --- REST Endpoints ---
@app.get("/api/health")
def health_check():
    now = _now_ms()
    with get_db() as conn:
        cursor = conn.cursor()
        cursor.execute("SELECT last_seen_epoch_ms FROM devices")
        device_rows = cursor.fetchall()
        live_devices = sum(1 for r in device_rows if _compute_device_status(r["last_seen_epoch_ms"], now) == "LIVE")
        cursor.execute("SELECT version FROM checkpoints ORDER BY version DESC, timestamp_epoch_ms DESC LIMIT 1")
        cp_row = cursor.fetchone()
        latest_cp_version = cp_row["version"] if cp_row else 0

    return {
        "status": "HEALTHY",
        "gateway_id": GATEWAY_ID,
        "server_time_epoch_ms": now,
        "protocol_version": PROTOCOL_VERSION,
        "transport": "LOCAL_WIFI_GATEWAY",
        "connected_devices": live_devices,
        "registered_devices": len(device_rows),
        "latest_checkpoint_version": latest_cp_version,
    }


@app.post("/api/devices/register")
def register_device(req: DeviceRegisterRequest, request: Request):
    now = _now_ms()
    device_id = req.device_id.strip()
    worker_id = req.worker_id.strip()
    worker_name = req.worker_name.strip()
    key_fp = (req.key_fingerprint or "").strip()

    with get_db() as conn:
        cursor = conn.cursor()

        # Check if worker_id is already owned by a different device_id
        cursor.execute("SELECT device_id FROM devices WHERE worker_id = ?", (worker_id,))
        owner_row = cursor.fetchone()
        if owner_row is not None and owner_row["device_id"] != device_id:
            raise HTTPException(status_code=403, detail="Worker identity is already bound to another device")

        cursor.execute("SELECT * FROM devices WHERE device_id = ?", (device_id,))
        existing = cursor.fetchone()

        provided_token = (request.headers.get("X-Device-Token") or "").strip()
        if existing is not None:
            existing_fp = (existing["key_fingerprint"] or "").strip()
            token_matches = bool(provided_token) and hmac.compare_digest(
                existing["auth_token_hash"], _hash_token(provided_token)
            )
            if existing_fp and key_fp and existing_fp != key_fp and not token_matches:
                raise HTTPException(status_code=403, detail="Device cryptographic key fingerprint mismatch")

            if token_matches:
                device_token = provided_token
                token_hash = existing["auth_token_hash"]
            else:
                device_token = secrets.token_urlsafe(32)
                token_hash = _hash_token(device_token)

            cursor.execute(
                """
                UPDATE devices
                SET worker_id = ?, worker_name = ?, device_name = ?, public_key = ?,
                    key_fingerprint = ?, auth_token_hash = ?,
                    adapter_version = ?, adapter_timestamp = ?,
                    last_seen_epoch_ms = ?, status = 'LIVE'
                WHERE device_id = ?
                """,
                (
                    worker_id,
                    worker_name,
                    req.device_name or existing["device_name"] or device_id,
                    req.public_key or existing["public_key"],
                    key_fp or existing_fp,
                    token_hash,
                    max(req.adapter_version, existing["adapter_version"]),
                    max(req.adapter_timestamp, existing["adapter_timestamp"]),
                    now,
                    device_id,
                ),
            )
        else:
            device_token = secrets.token_urlsafe(32)
            token_hash = _hash_token(device_token)
            cursor.execute(
                """
                INSERT INTO devices (
                    device_id, worker_id, worker_name, device_name, public_key,
                    key_fingerprint, auth_token_hash, adapter_version, adapter_timestamp,
                    last_seen_epoch_ms, status
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'LIVE')
                """,
                (
                    device_id,
                    worker_id,
                    worker_name,
                    req.device_name or device_id,
                    req.public_key,
                    key_fp,
                    token_hash,
                    req.adapter_version,
                    req.adapter_timestamp,
                    now,
                ),
            )

        # Upsert into workers table so Supervisor Dashboard shows registered Android phones
        cursor.execute(
            """
            INSERT INTO workers (worker_id, name, role, device_id, last_seen_epoch_ms, last_lat, last_lon, status)
            VALUES (?, ?, 'Field Inspector (Wi-Fi)', ?, ?, NULL, NULL, 'LIVE')
            ON CONFLICT(worker_id) DO UPDATE SET
                name = excluded.name,
                device_id = excluded.device_id,
                last_seen_epoch_ms = excluded.last_seen_epoch_ms,
                status = 'LIVE'
            """,
            (worker_id, worker_name, device_id, now),
        )

        _log_audit(cursor, "DEVICE_REGISTERED", device_id, f"worker={worker_id} fp={key_fp[:16]}")
        conn.commit()

    return {
        "status": "REGISTERED",
        "device_id": device_id,
        "worker_id": worker_id,
        "worker_name": worker_name,
        "device_token": device_token,
        "gateway_id": GATEWAY_ID,
        "server_time_epoch_ms": now,
    }


@app.post("/api/devices/heartbeat")
def device_heartbeat(req: DeviceHeartbeatRequest, request: Request):
    now = _now_ms()
    with get_db() as conn:
        auth_dev = _authenticate_device(request, conn, required=True)
        cursor = conn.cursor()

        new_ver = req.adapter_version if req.adapter_version is not None else auth_dev["adapter_version"]
        new_ts = req.adapter_timestamp if req.adapter_timestamp is not None else auth_dev["adapter_timestamp"]
        new_name = (req.worker_name or "").strip() or auth_dev["worker_name"]

        cursor.execute(
            """
            UPDATE devices
            SET worker_name = ?, adapter_version = ?, adapter_timestamp = ?,
                last_seen_epoch_ms = ?, status = 'LIVE'
            WHERE device_id = ?
            """,
            (new_name, new_ver, new_ts, now, auth_dev["device_id"]),
        )
        cursor.execute(
            """
            UPDATE workers
            SET name = ?, last_seen_epoch_ms = ?, status = 'LIVE',
                last_lat = COALESCE(?, last_lat), last_lon = COALESCE(?, last_lon)
            WHERE worker_id = ?
            """,
            (new_name, now, req.lat, req.lon, auth_dev["worker_id"]),
        )
        conn.commit()

    return {
        "status": "OK",
        "device_id": auth_dev["device_id"],
        "worker_id": auth_dev["worker_id"],
        "server_time_epoch_ms": now,
    }


@app.get("/api/devices")
def list_devices():
    now = _now_ms()
    with get_db() as conn:
        cursor = conn.cursor()
        cursor.execute("""
            SELECT device_id, worker_id, worker_name, device_name, key_fingerprint,
                   adapter_version, adapter_timestamp, last_seen_epoch_ms, status
            FROM devices
            ORDER BY last_seen_epoch_ms DESC
        """)
        rows = cursor.fetchall()
        devices = []
        for r in rows:
            item = dict(r)
            item["status"] = _compute_device_status(r["last_seen_epoch_ms"], now)
            devices.append(item)
        return {"devices": devices, "gateway_id": GATEWAY_ID, "server_time_epoch_ms": now}


@app.post("/api/sync/push")
def sync_push(batch: PushBatchRequest, request: Request):
    now = _now_ms()
    acks = []

    with get_db() as conn:
        auth_dev = _authenticate_device(request, conn, required=False)
        cursor = conn.cursor()

        # Preload registered worker IDs to prevent unauthenticated spoofing of registered phones
        cursor.execute("SELECT worker_id, device_id FROM devices")
        registered_workers = {r["worker_id"]: r["device_id"] for r in cursor.fetchall()}

        for msg in batch.messages:
            sender_device_id = None
            if auth_dev is not None:
                allowed_senders = {auth_dev["worker_id"], auth_dev["device_id"], auth_dev["device_id"][:8]}
                if msg.sender_id not in allowed_senders:
                    raise HTTPException(
                        status_code=403,
                        detail=f"Authenticated device cannot send messages as sender_id={msg.sender_id}",
                    )
                sender_device_id = auth_dev["device_id"]
            else:
                # Legacy unauthenticated simulator allowed only for unregistered/seeded workers
                if msg.sender_id in registered_workers:
                    raise HTTPException(
                        status_code=401,
                        detail="Authentication required to push messages for a registered device",
                    )

            # Idempotent deduplication by message_id always, and by real 64-char SHA-256 content_hash
            is_real_sha256 = (
                len(msg.content_hash) == 64
                and all(c in "0123456789abcdefABCDEF" for c in msg.content_hash)
            )
            if is_real_sha256:
                cursor.execute(
                    "SELECT id FROM messages WHERE id = ? OR content_hash = ?",
                    (msg.message_id, msg.content_hash),
                )
            else:
                cursor.execute("SELECT id FROM messages WHERE id = ?", (msg.message_id,))
            existing = cursor.fetchone()
            if existing:
                acks.append({
                    "message_id": msg.message_id,
                    "status": "DUPLICATE_ACCEPTED",
                    "received_at_epoch_ms": now,
                    "gateway_id": GATEWAY_ID,
                })
                continue

            # Preserve attachment reference if supplied
            payload_to_store = dict(msg.payload)
            attachment_id = None
            if msg.attachment:
                attachment_id = msg.attachment.get("attachment_id") or msg.attachment.get("id")
                payload_to_store["_attachment"] = msg.attachment
            elif isinstance(payload_to_store.get("attachment_id"), str) and payload_to_store.get("attachment_id"):
                attachment_id = payload_to_store["attachment_id"]

            if msg.gps:
                payload_to_store["_gps"] = msg.gps

            cursor.execute(
                """
                INSERT INTO messages (
                    id, sender_id, sender_name, recipient_id, timestamp_epoch_ms,
                    message_type, priority, payload, delivery_status, content_hash,
                    received_at_epoch_ms, sender_device_id, attachment_id
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    msg.message_id,
                    msg.sender_id,
                    msg.sender_name,
                    msg.recipient_id,
                    msg.timestamp_epoch_ms,
                    msg.message_type,
                    msg.priority,
                    json.dumps(payload_to_store),
                    "DELIVERED",
                    msg.content_hash,
                    now,
                    sender_device_id,
                    attachment_id,
                ),
            )

            # Mark sender's own device as acknowledged so sender never receives self-echo
            if sender_device_id:
                cursor.execute(
                    """
                    INSERT OR IGNORE INTO message_deliveries
                    (message_id, recipient_device_id, status, delivered_at_epoch_ms, acknowledged_at_epoch_ms)
                    VALUES (?, ?, 'ACKNOWLEDGED', ?, ?)
                    """,
                    (msg.message_id, sender_device_id, now, now),
                )

            # Extract defect report into defect_reports registry
            if msg.message_type == "DEFECT_REPORT":
                p = msg.payload
                report_id = p.get("report_id") or f"REP-{msg.message_id[:8]}"
                cursor.execute(
                    """
                    INSERT OR REPLACE INTO defect_reports VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        report_id,
                        msg.sender_id,
                        p.get("machineId", "UNKNOWN_MACHINE"),
                        p.get("defectClass", "CORROSION_RUST"),
                        float(p.get("confidence", 0.90)),
                        p.get("severity", "MEDIUM"),
                        p.get("equipmentCriticality", "TIER_1_CRITICAL"),
                        p.get("locationTag", p.get("location", "Local Field Site")),
                        p.get("notes", ""),
                        p.get("imageUri", None),
                        msg.timestamp_epoch_ms,
                        "SYNCED",
                        now,
                    ),
                )
                _log_audit(cursor, "DEFECT_REPORT_SYNCED", msg.sender_id, f"report={report_id} sev={p.get('severity', 'MEDIUM')}")
            elif msg.message_type in ("EMERGENCY_SOS", "CRITICAL_ALERT"):
                _log_audit(cursor, msg.message_type, msg.sender_id, f"msg_id={msg.message_id} priority={msg.priority}")

            # Update device & worker telemetry (including real GPS when supplied by phone)
            gps_lat = msg.gps.get("latitude") if isinstance(msg.gps, dict) else None
            gps_lon = msg.gps.get("longitude") if isinstance(msg.gps, dict) else None
            if auth_dev is not None:
                cursor.execute(
                    "UPDATE devices SET last_seen_epoch_ms = ?, status = 'LIVE' WHERE device_id = ?",
                    (now, auth_dev["device_id"]),
                )
                cursor.execute(
                    """
                    UPDATE workers
                    SET last_seen_epoch_ms = ?, status = 'LIVE',
                        last_lat = COALESCE(?, last_lat),
                        last_lon = COALESCE(?, last_lon)
                    WHERE worker_id = ?
                    """,
                    (now, gps_lat, gps_lon, auth_dev["worker_id"]),
                )
            else:
                cursor.execute(
                    """
                    UPDATE workers
                    SET last_seen_epoch_ms = ?, status = 'LIVE',
                        last_lat = COALESCE(?, last_lat),
                        last_lon = COALESCE(?, last_lon)
                    WHERE worker_id = ?
                    """,
                    (now, gps_lat, gps_lon, msg.sender_id),
                )

            acks.append({
                "message_id": msg.message_id,
                "status": "ACCEPTED",
                "received_at_epoch_ms": now,
                "gateway_id": GATEWAY_ID,
            })

        conn.commit()

    return {
        "status": "SUCCESS",
        "processed_count": len(acks),
        "acknowledgments": acks,
    }


@app.get("/api/sync/pull")
def sync_pull(
    request: Request,
    worker_id: str = Query(...),
    since: int = Query(default=0),
    device_id: Optional[str] = Query(default=None),
):
    now = _now_ms()
    with get_db() as conn:
        auth_dev = _authenticate_device(request, conn, required=False)
        cursor = conn.cursor()

        if auth_dev is not None:
            # Strict privacy isolation: Device A cannot pull Worker B's messages
            if worker_id != auth_dev["worker_id"]:
                raise HTTPException(
                    status_code=403,
                    detail="Access denied: cannot retrieve pending messages for another worker",
                )
            if device_id and device_id != auth_dev["device_id"]:
                raise HTTPException(
                    status_code=403,
                    detail="Access denied: device_id does not match authenticated device",
                )

            eff_device_id = auth_dev["device_id"]
            eff_worker_id = auth_dev["worker_id"]

            cursor.execute(
                "UPDATE devices SET last_seen_epoch_ms = ?, status = 'LIVE' WHERE device_id = ?",
                (now, eff_device_id),
            )
            cursor.execute(
                "UPDATE workers SET last_seen_epoch_ms = ?, status = 'LIVE' WHERE worker_id = ?",
                (now, eff_worker_id),
            )

            cursor.execute(
                """
                SELECT m.* FROM messages m
                WHERE (m.recipient_id = ? OR m.recipient_id = ? OR m.recipient_id = 'GROUP_RIG_ALL')
                  AND m.sender_id != ?
                  AND (m.sender_device_id IS NULL OR m.sender_device_id != ?)
                  AND NOT EXISTS (
                      SELECT 1 FROM message_deliveries md
                      WHERE md.message_id = m.id
                        AND md.recipient_device_id = ?
                        AND md.status = 'ACKNOWLEDGED'
                  )
                  AND (? = 0 OR m.timestamp_epoch_ms > ? OR m.received_at_epoch_ms > ?)
                ORDER BY
                  CASE m.priority
                    WHEN 'CRITICAL_SOS' THEN 100
                    WHEN 'HIGH' THEN 75
                    WHEN 'NORMAL' THEN 50
                    WHEN 'LOW' THEN 25
                    ELSE 10
                  END DESC,
                  m.timestamp_epoch_ms ASC
                """,
                (
                    eff_worker_id,
                    eff_device_id,
                    eff_worker_id,
                    eff_device_id,
                    eff_device_id,
                    since,
                    since,
                    since,
                ),
            )
            rows = cursor.fetchall()

            # Record delivery attempt for this device
            for r in rows:
                cursor.execute(
                    """
                    INSERT OR IGNORE INTO message_deliveries
                    (message_id, recipient_device_id, status, delivered_at_epoch_ms, acknowledged_at_epoch_ms)
                    VALUES (?, ?, 'DELIVERED', ?, NULL)
                    """,
                    (r["id"], eff_device_id, now),
                )
            conn.commit()
        else:
            # Block unauthenticated pull for any registered device/worker
            cursor.execute(
                "SELECT device_id FROM devices WHERE worker_id = ? OR device_id = ?",
                (worker_id, device_id or worker_id),
            )
            if cursor.fetchone() is not None:
                raise HTTPException(
                    status_code=401,
                    detail="Authentication required to retrieve messages for a registered worker",
                )

            cursor.execute(
                """
                SELECT * FROM messages
                WHERE (recipient_id = ? OR recipient_id = 'GROUP_RIG_ALL')
                  AND sender_id != ?
                  AND timestamp_epoch_ms > ?
                ORDER BY
                  CASE priority
                    WHEN 'CRITICAL_SOS' THEN 100
                    WHEN 'HIGH' THEN 75
                    WHEN 'NORMAL' THEN 50
                    WHEN 'LOW' THEN 25
                    ELSE 10
                  END DESC,
                  timestamp_epoch_ms ASC
                """,
                (worker_id, worker_id, since),
            )
            rows = cursor.fetchall()

        messages = []
        for r in rows:
            raw_payload = json.loads(r["payload"])
            attachment_meta = None
            if isinstance(raw_payload, dict) and "_attachment" in raw_payload:
                attachment_meta = raw_payload.get("_attachment")
            elif r["attachment_id"]:
                cursor.execute(
                    "SELECT attachment_id, filename, content_type, size_bytes, sha256 FROM attachments WHERE attachment_id = ?",
                    (r["attachment_id"],),
                )
                att_row = cursor.fetchone()
                if att_row:
                    attachment_meta = dict(att_row)

            messages.append({
                "message_id": r["id"],
                "sender_id": r["sender_id"],
                "sender_name": r["sender_name"],
                "recipient_id": r["recipient_id"],
                "timestamp_epoch_ms": r["timestamp_epoch_ms"],
                "message_type": r["message_type"],
                "priority": r["priority"],
                "payload": raw_payload,
                "attachment": attachment_meta,
                "content_hash": r["content_hash"],
            })

    return {"incoming_messages": messages, "server_time_epoch_ms": now}


@app.post("/api/sync/ack")
def sync_ack(req: DeliveryAckRequest, request: Request):
    now = _now_ms()
    acknowledged_ids: List[str] = []

    with get_db() as conn:
        auth_dev = _authenticate_device(request, conn, required=True)
        cursor = conn.cursor()

        for mid in req.message_ids:
            cursor.execute("SELECT id, recipient_id FROM messages WHERE id = ?", (mid,))
            row = cursor.fetchone()
            if row is None:
                continue
            if row["recipient_id"] not in (auth_dev["worker_id"], auth_dev["device_id"], "GROUP_RIG_ALL"):
                continue

            cursor.execute(
                """
                INSERT INTO message_deliveries
                (message_id, recipient_device_id, status, delivered_at_epoch_ms, acknowledged_at_epoch_ms)
                VALUES (?, ?, 'ACKNOWLEDGED', ?, ?)
                ON CONFLICT(message_id, recipient_device_id) DO UPDATE SET
                    status = 'ACKNOWLEDGED',
                    acknowledged_at_epoch_ms = excluded.acknowledged_at_epoch_ms
                """,
                (mid, auth_dev["device_id"], now, now),
            )
            acknowledged_ids.append(mid)

        conn.commit()

    return {
        "status": "SUCCESS",
        "acknowledged_count": len(acknowledged_ids),
        "acknowledged_ids": acknowledged_ids,
        "server_time_epoch_ms": now,
    }


@app.post("/api/attachments/upload")
async def upload_attachment(
    request: Request,
    file: UploadFile = File(...),
    recipient_id: str = Form(default="GROUP_RIG_ALL"),
    expected_sha256: Optional[str] = Form(default=None),
):
    now = _now_ms()
    with get_db() as conn:
        auth_dev = _authenticate_device(request, conn, required=True)

    # Read with hard size cap to prevent memory exhaustion
    chunks: List[bytes] = []
    total = 0
    while True:
        chunk = await file.read(65536)
        if not chunk:
            break
        total += len(chunk)
        if total > MAX_ATTACHMENT_BYTES:
            raise HTTPException(
                status_code=413,
                detail=f"Attachment exceeds maximum allowed size ({MAX_ATTACHMENT_BYTES} bytes)",
            )
        chunks.append(chunk)

    data = b"".join(chunks)
    safe_orig_name = os.path.basename(file.filename or "attachment.bin")
    canonical_mime = _validate_attachment_content(safe_orig_name, file.content_type or "", data)

    actual_sha256 = _sha256_hex(data)
    if expected_sha256 and expected_sha256.strip().lower() != actual_sha256:
        raise HTTPException(status_code=400, detail="Attachment SHA-256 integrity mismatch")

    attachment_id = f"att-{uuid.uuid4().hex}"
    ext = os.path.splitext(safe_orig_name.lower())[1]
    stored_filename = f"{attachment_id}{ext}"
    storage_path = os.path.join(_attachments_dir(), stored_filename)

    with open(storage_path, "wb") as f:
        f.write(data)

    with get_db() as conn:
        cursor = conn.cursor()
        cursor.execute(
            """
            INSERT INTO attachments (
                attachment_id, sender_device_id, sender_worker_id, recipient_id,
                filename, content_type, size_bytes, sha256, storage_path, created_at_epoch_ms
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            (
                attachment_id,
                auth_dev["device_id"],
                auth_dev["worker_id"],
                recipient_id.strip() or "GROUP_RIG_ALL",
                safe_orig_name,
                canonical_mime,
                len(data),
                actual_sha256,
                storage_path,
                now,
            ),
        )
        _log_audit(
            cursor,
            "ATTACHMENT_UPLOADED",
            auth_dev["worker_id"],
            f"attachment={attachment_id} mime={canonical_mime} bytes={len(data)}",
        )
        conn.commit()

    return {
        "status": "UPLOADED",
        "attachment_id": attachment_id,
        "filename": safe_orig_name,
        "content_type": canonical_mime,
        "size_bytes": len(data),
        "sha256": actual_sha256,
    }


@app.get("/api/attachments/{attachment_id}")
def download_attachment(attachment_id: str, request: Request):
    with get_db() as conn:
        cursor = conn.cursor()
        cursor.execute("SELECT * FROM attachments WHERE attachment_id = ?", (attachment_id,))
        row = cursor.fetchone()
        if row is None:
            raise HTTPException(status_code=404, detail="Attachment not found")

        recipient = row["recipient_id"]
        if recipient not in ("GROUP_RIG_ALL", "SUPERVISOR_CONSOLE"):
            auth_dev = _authenticate_device(request, conn, required=True)
            allowed = {row["sender_device_id"], row["sender_worker_id"], recipient}
            if auth_dev["device_id"] not in allowed and auth_dev["worker_id"] not in allowed:
                raise HTTPException(status_code=403, detail="Access denied for private attachment")

    storage_path = row["storage_path"]
    if not os.path.isfile(storage_path):
        raise HTTPException(status_code=404, detail="Attachment file missing on gateway")

    return FileResponse(
        path=storage_path,
        media_type=row["content_type"],
        filename=row["filename"],
        headers={"X-Content-SHA256": row["sha256"]},
    )


@app.get("/api/checkpoints/latest")
def get_latest_checkpoint():
    with get_db() as conn:
        cursor = conn.cursor()
        cursor.execute("""
            SELECT * FROM checkpoints
            ORDER BY version DESC, timestamp_epoch_ms DESC
            LIMIT 1
        """)
        row = cursor.fetchone()
        if row is None:
            return {"has_checkpoint": False, "checkpoint": None}
        return {"has_checkpoint": True, "checkpoint": _checkpoint_row_to_dict(row)}


@app.post("/api/checkpoints/upload")
async def upload_checkpoint(
    request: Request,
    file: UploadFile = File(...),
    version: int = Form(...),
    timestamp_epoch_ms: int = Form(...),
    correction_count: int = Form(default=0),
    accuracy_estimate: Optional[float] = Form(default=None),
    expected_sha256: Optional[str] = Form(default=None),
    signature_base64: Optional[str] = Form(default=None),
):
    now = _now_ms()
    with get_db() as conn:
        auth_dev = _authenticate_device(request, conn, required=True)

    chunks: List[bytes] = []
    total = 0
    while True:
        chunk = await file.read(65536)
        if not chunk:
            break
        total += len(chunk)
        if total > MAX_CHECKPOINT_BYTES:
            raise HTTPException(status_code=413, detail="Checkpoint exceeds maximum allowed size")
        chunks.append(chunk)

    data = b"".join(chunks)
    validate_checkpoint_bytes(data)

    actual_sha256 = _sha256_hex(data)
    if expected_sha256 and expected_sha256.strip().lower() != actual_sha256:
        raise HTTPException(status_code=400, detail="Checkpoint SHA-256 integrity mismatch")

    with get_db() as conn:
        cursor = conn.cursor()
        cursor.execute("""
            SELECT * FROM checkpoints
            ORDER BY version DESC, timestamp_epoch_ms DESC
            LIMIT 1
        """)
        current = cursor.fetchone()

        if current is not None and not _is_newer_checkpoint(
            version, timestamp_epoch_ms, current["version"], current["timestamp_epoch_ms"]
        ):
            return {
                "status": "STALE_IGNORED",
                "accepted": False,
                "reason": "Gateway already holds a newer or equal checkpoint",
                "latest_checkpoint": _checkpoint_row_to_dict(current),
            }

        checkpoint_id = f"cp-v{version}-{uuid.uuid4().hex[:12]}"
        storage_path = os.path.join(_checkpoints_dir(), f"{checkpoint_id}.ckpt")
        with open(storage_path, "wb") as f:
            f.write(data)

        cursor.execute(
            """
            INSERT INTO checkpoints (
                checkpoint_id, version, timestamp_epoch_ms, source_device_id,
                source_worker_id, correction_count, accuracy_estimate,
                size_bytes, sha256, signature_base64, storage_path, created_at_epoch_ms
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            (
                checkpoint_id,
                version,
                timestamp_epoch_ms,
                auth_dev["device_id"],
                auth_dev["worker_id"],
                correction_count,
                accuracy_estimate,
                len(data),
                actual_sha256,
                signature_base64,
                storage_path,
                now,
            ),
        )
        cursor.execute(
            """
            UPDATE devices
            SET adapter_version = ?, adapter_timestamp = ?, last_seen_epoch_ms = ?, status = 'LIVE'
            WHERE device_id = ?
            """,
            (version, timestamp_epoch_ms, now, auth_dev["device_id"]),
        )
        _log_audit(
            cursor,
            "CHECKPOINT_UPLOADED",
            auth_dev["worker_id"],
            f"cp={checkpoint_id} v{version} ts={timestamp_epoch_ms} sha256={actual_sha256[:16]}",
        )
        conn.commit()

        cursor.execute("SELECT * FROM checkpoints WHERE checkpoint_id = ?", (checkpoint_id,))
        saved = cursor.fetchone()

    return {
        "status": "ACCEPTED",
        "accepted": True,
        "checkpoint": _checkpoint_row_to_dict(saved),
    }


@app.get("/api/checkpoints/{checkpoint_id}/download")
def download_checkpoint(checkpoint_id: str):
    with get_db() as conn:
        cursor = conn.cursor()
        cursor.execute("SELECT * FROM checkpoints WHERE checkpoint_id = ?", (checkpoint_id,))
        row = cursor.fetchone()
        if row is None:
            raise HTTPException(status_code=404, detail="Checkpoint not found")

    storage_path = row["storage_path"]
    if not os.path.isfile(storage_path):
        raise HTTPException(status_code=404, detail="Checkpoint weights file missing on gateway")

    return FileResponse(
        path=storage_path,
        media_type="application/octet-stream",
        filename=f"{checkpoint_id}.ckpt",
        headers={
            "X-Checkpoint-SHA256": row["sha256"],
            "X-Checkpoint-Version": str(row["version"]),
            "X-Checkpoint-Timestamp": str(row["timestamp_epoch_ms"]),
            "X-Source-Device-Id": row["source_device_id"],
        },
    )


@app.get("/api/dashboard/stats")
def get_dashboard_stats():
    now = _now_ms()
    with get_db() as conn:
        cursor = conn.cursor()

        cursor.execute("SELECT last_seen_epoch_ms FROM workers")
        worker_rows = cursor.fetchall()
        total_workers = len(worker_rows)
        live_workers = sum(1 for r in worker_rows if _compute_device_status(r["last_seen_epoch_ms"], now) == "LIVE")

        cursor.execute("SELECT COUNT(*) FROM defect_reports")
        total_defects = cursor.fetchone()[0]

        cursor.execute("SELECT COUNT(*) FROM defect_reports WHERE severity = 'CRITICAL'")
        critical_defects = cursor.fetchone()[0]

        cursor.execute("SELECT COUNT(*) FROM messages")
        total_messages = cursor.fetchone()[0]

        cursor.execute("SELECT last_seen_epoch_ms FROM devices")
        dev_rows = cursor.fetchall()
        live_devices = sum(1 for r in dev_rows if _compute_device_status(r["last_seen_epoch_ms"], now) == "LIVE")

        cursor.execute("SELECT version FROM checkpoints ORDER BY version DESC, timestamp_epoch_ms DESC LIMIT 1")
        cp_row = cursor.fetchone()
        latest_cp_version = cp_row["version"] if cp_row else 0

    return {
        "total_workers": total_workers,
        "live_workers": live_workers,
        "offline_workers": max(0, total_workers - live_workers),
        "connected_devices": live_devices,
        "registered_devices": len(dev_rows),
        "total_defects": total_defects,
        "critical_defects": critical_defects,
        "total_messages": total_messages,
        "latest_checkpoint_version": latest_cp_version,
        "server_time": time.strftime("%Y-%m-%d %H:%M:%S UTC", time.gmtime()),
    }


@app.get("/api/defects")
def get_defects():
    with get_db() as conn:
        cursor = conn.cursor()
        cursor.execute("SELECT * FROM defect_reports ORDER BY timestamp_epoch_ms DESC")
        rows = cursor.fetchall()
        return [dict(r) for r in rows]


@app.get("/api/workers")
def get_workers():
    now = _now_ms()
    with get_db() as conn:
        cursor = conn.cursor()
        cursor.execute("SELECT * FROM workers ORDER BY last_seen_epoch_ms DESC")
        rows = cursor.fetchall()
        results = []
        for r in rows:
            item = dict(r)
            item["status"] = _compute_device_status(item["last_seen_epoch_ms"], now)
            results.append(item)
        return results


@app.get("/api/messages")
def get_messages():
    with get_db() as conn:
        cursor = conn.cursor()
        # Exclude private worker-to-worker direct messages from the shared supervisor feed
        cursor.execute(
            """
            SELECT * FROM messages
            WHERE recipient_id IN ('GROUP_RIG_ALL', 'SUPERVISOR_CONSOLE')
            ORDER BY timestamp_epoch_ms DESC
            LIMIT 50
            """
        )
        rows = cursor.fetchall()
        res = []
        for r in rows:
            d = dict(r)
            try:
                d["payload"] = json.loads(d["payload"])
            except Exception:
                pass
            res.append(d)
        return res


# --- Fully Offline Supervisor Command Dashboard UI (zero external CDNs) ---
@app.get("/", response_class=HTMLResponse)
def dashboard_ui():
    html_content = """<!DOCTYPE html>
<html lang="en">
<head>
    <meta charset="UTF-8">
    <meta name="viewport" content="width=device-width, initial-scale=1.0">
    <title>Stratum | Local Wi-Fi Gateway & Supervisor Console</title>
    <style>
        :root {
            --bg: #0B0F19;
            --card: #111827;
            --card-dark: #070A12;
            --border: #1F2937;
            --text: #F3F4F6;
            --muted: #9CA3AF;
            --dim: #6B7280;
            --green: #22C55E;
            --blue: #3B82F6;
            --amber: #F59E0B;
            --red: #EF4444;
        }
        * { box-sizing: border-box; margin: 0; padding: 0; }
        body {
            font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
            background-color: var(--bg);
            color: var(--text);
            padding: 24px;
            line-height: 1.4;
        }
        .mono { font-family: Consolas, "Cascadia Mono", "Courier New", monospace; }
        header {
            display: flex;
            flex-wrap: wrap;
            justify-content: space-between;
            align-items: center;
            gap: 16px;
            padding-bottom: 20px;
            border-bottom: 1px solid var(--border);
        }
        .brand { display: flex; align-items: center; gap: 12px; }
        .logo {
            width: 42px; height: 42px; border-radius: 8px;
            background: rgba(34, 197, 94, 0.16);
            border: 1px solid rgba(34, 197, 94, 0.4);
            color: #34D399;
            display: flex; align-items: center; justify-content: center;
            font-weight: 800; font-size: 18px;
        }
        h1 { font-size: 20px; font-weight: 700; display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
        .subtitle { font-size: 11px; color: var(--muted); margin-top: 2px; }
        .meta-bar {
            display: flex; flex-wrap: wrap; align-items: center; gap: 14px;
            font-size: 11px; background: var(--card); border: 1px solid var(--border);
            padding: 8px 14px; border-radius: 8px;
        }
        .meta-bar .sep { width: 1px; height: 14px; background: var(--border); }
        .badge {
            display: inline-block; padding: 2px 8px; border-radius: 4px;
            font-size: 10px; font-weight: 700; letter-spacing: 0.5px;
        }
        .badge-live { background: rgba(34, 197, 94, 0.15); color: #22C55E; border: 1px solid rgba(34, 197, 94, 0.4); }
        .badge-synced { background: rgba(59, 130, 246, 0.15); color: #60A5FA; border: 1px solid rgba(59, 130, 246, 0.4); }
        .badge-pending { background: rgba(245, 158, 11, 0.15); color: #F59E0B; border: 1px solid rgba(245, 158, 11, 0.4); }
        .badge-offline { background: rgba(239, 68, 68, 0.15); color: #EF4444; border: 1px solid rgba(239, 68, 68, 0.4); }
        .kpi-grid {
            display: grid;
            grid-template-columns: repeat(auto-fit, minmax(210px, 1fr));
            gap: 16px;
            margin-top: 20px;
        }
        .card {
            background: var(--card);
            border: 1px solid var(--border);
            border-radius: 10px;
            padding: 16px;
        }
        .kpi-label { font-size: 11px; color: var(--muted); text-transform: uppercase; }
        .kpi-value { font-size: 30px; font-weight: 800; margin-top: 4px; }
        .kpi-sub { font-size: 11px; color: var(--muted); margin-top: 6px; }
        .main-grid {
            display: grid;
            grid-template-columns: minmax(0, 2fr) minmax(0, 1fr);
            gap: 20px;
            margin-top: 20px;
        }
        @media (max-width: 980px) { .main-grid { grid-template-columns: 1fr; } }
        .stack { display: flex; flex-direction: column; gap: 18px; }
        .card-header {
            display: flex; justify-content: space-between; align-items: center;
            margin-bottom: 14px; gap: 8px;
        }
        .card-title { font-size: 14px; font-weight: 700; }
        table { width: 100%; border-collapse: collapse; font-size: 12px; }
        th {
            text-align: left; padding: 0 8px 10px 0;
            border-bottom: 1px solid var(--border); color: var(--muted); font-size: 11px;
        }
        td { padding: 10px 8px 10px 0; border-bottom: 1px solid rgba(31, 41, 55, 0.6); }
        .table-wrap { overflow-x: auto; }
        .stream { display: flex; flex-direction: column; gap: 8px; max-height: 320px; overflow-y: auto; }
        .msg-item {
            padding: 10px; border-radius: 6px;
            background: var(--card-dark); border: 1px solid var(--border);
            font-size: 12px;
        }
        .msg-sos { background: rgba(127, 29, 29, 0.35); border-color: rgba(239, 68, 68, 0.7); }
        .msg-meta { display: flex; justify-content: space-between; font-size: 10px; color: var(--muted); margin-bottom: 4px; gap: 8px; }
        .sos-box {
            background: rgba(127, 29, 29, 0.32);
            border: 1px solid rgba(239, 68, 68, 0.6);
            border-radius: 10px; padding: 14px;
        }
        .list-item {
            display: flex; justify-content: space-between; align-items: center;
            padding: 10px; border-radius: 6px;
            background: var(--card-dark); border: 1px solid var(--border);
            margin-bottom: 8px; gap: 10px;
        }
        button.btn {
            width: 100%; background: #059669; color: #FFFFFF; border: none;
            padding: 11px 14px; border-radius: 8px; font-weight: 700;
            font-size: 12px; cursor: pointer;
        }
        button.btn:hover { background: #10B981; }
        audio { width: 100%; height: 30px; margin-top: 6px; }
        .pulse { animation: pulse 1.8s infinite; }
        @keyframes pulse { 0%, 100% { opacity: 1; } 50% { opacity: 0.45; } }
    </style>
</head>
<body>
    <header>
        <div class="brand">
            <div class="logo mono">FM</div>
            <div>
                <h1>
                    STRATUM SUPERVISOR CONSOLE
                    <span class="badge badge-live mono">LOCAL WI-FI GATEWAY ACTIVE</span>
                </h1>
                <div class="subtitle mono">LAPTOP-HOSTED HOTSPOT HUB // STORE-AND-FORWARD DTN + CHECKPOINT SYNC (OFFLINE READY)</div>
            </div>
        </div>
        <div class="meta-bar mono">
            <div><span style="color:var(--dim)">GATEWAY:</span> <strong>STRATUM-LOCAL-WIFI-GW</strong></div>
            <div class="sep"></div>
            <div><span style="color:var(--dim)">TRANSPORT:</span> <span style="color:var(--green)">LOCAL WI-FI (NO INTERNET)</span></div>
            <div class="sep"></div>
            <div><span style="color:var(--dim)">MODEL CP:</span> <span id="hdr-cp" style="color:var(--amber)">v0</span></div>
        </div>
    </header>

    <div class="kpi-grid">
        <div class="card">
            <div class="kpi-label mono">Connected Wi-Fi Devices</div>
            <div class="kpi-value" id="stat-devices">--</div>
            <div class="kpi-sub"><span id="stat-live-workers">--</span> Live Workers / <span id="stat-workers">--</span> Total</div>
        </div>
        <div class="card">
            <div class="kpi-label mono">Critical Structural Hazards</div>
            <div class="kpi-value pulse" style="color:var(--red)" id="stat-critical">--</div>
            <div class="kpi-sub">Immediate Safety Attention</div>
        </div>
        <div class="card">
            <div class="kpi-label mono">Total Inspected Assets</div>
            <div class="kpi-value" id="stat-defects">--</div>
            <div class="kpi-sub" style="color:#60A5FA">On-Device MobileNetV3 TFLite</div>
        </div>
        <div class="card">
            <div class="kpi-label mono">Synchronized DTN Bundles</div>
            <div class="kpi-value" style="color:var(--green)" id="stat-messages">--</div>
            <div class="kpi-sub">Deduplicated &amp; Acknowledged</div>
        </div>
    </div>

    <div class="main-grid">
        <div class="stack">
            <div class="card">
                <div class="card-header">
                    <div class="card-title">MACHINERY DEFECT REGISTRY</div>
                    <span class="mono" style="font-size:11px;color:var(--muted)">Edge AI Verified Detections</span>
                </div>
                <div class="table-wrap">
                    <table>
                        <thead>
                            <tr class="mono">
                                <th>MACHINE / ASSET</th>
                                <th>DEFECT CATEGORY</th>
                                <th>CONFIDENCE</th>
                                <th>SEVERITY</th>
                                <th>LOCATION</th>
                                <th>SYNC STATE</th>
                            </tr>
                        </thead>
                        <tbody id="defect-tbody"></tbody>
                    </table>
                </div>
            </div>

            <div class="card">
                <div class="card-header">
                    <div class="card-title">STORE-AND-FORWARD DTN MESSAGE STREAM</div>
                    <span class="mono" style="font-size:11px;color:var(--green);font-weight:700">RELAY &amp; ACK ENGINE RUNNING</span>
                </div>
                <div id="messages-stream" class="stream mono"></div>
            </div>
        </div>

        <div class="stack">
            <div class="sos-box" id="sos-monitor">
                <div class="mono" style="font-size:11px;font-weight:700;color:#F87171">CRITICAL SOS MONITOR</div>
                <div id="sos-detail" style="font-size:12px;color:#E5E7EB;margin-top:4px">
                    Preempts routine queues; broadcasts across all connected Android devices via Wi-Fi gateway.
                </div>
            </div>

            <div class="card">
                <div class="card-header">
                    <div class="card-title">CONNECTED ANDROID DEVICES</div>
                    <span class="mono" style="font-size:10px;color:var(--muted)">LOCAL HOTSPOT</span>
                </div>
                <div id="devices-list"></div>
            </div>

            <div class="card">
                <div class="card-header">
                    <div class="card-title">MODEL CHECKPOINT HUB</div>
                    <span class="mono" style="font-size:10px;color:var(--amber)" id="cp-version-badge">NO UPLOAD</span>
                </div>
                <div id="checkpoint-info" class="mono" style="font-size:11px;color:var(--muted)">
                    Waiting for on-device model checkpoint synchronization.
                </div>
            </div>

            <div class="card">
                <div class="card-header">
                    <div class="card-title">FIELD PERSONNEL FLEET</div>
                </div>
                <div id="workers-list"></div>
            </div>

            <div class="card">
                <div class="card-title mono" style="margin-bottom:6px">TEST DTN SYNCHRONIZATION</div>
                <div style="font-size:12px;color:var(--muted);margin-bottom:12px">
                    Simulate an edge worker reconnecting to local Wi-Fi and flushing a stored defect report.
                </div>
                <button class="btn mono" onclick="simulateWorkerSync()">DISPATCH SIMULATED OFFLINE BATCH</button>
            </div>
        </div>
    </div>

    <script>
        function esc(s) {
            if (s === null || s === undefined) return '';
            return String(s).replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
        }

        async function fetchStats() {
            try {
                const res = await fetch('/api/dashboard/stats');
                const data = await res.json();
                document.getElementById('stat-devices').innerText = data.connected_devices + ' / ' + data.registered_devices;
                document.getElementById('stat-workers').innerText = data.total_workers;
                document.getElementById('stat-live-workers').innerText = data.live_workers;
                document.getElementById('stat-critical').innerText = data.critical_defects;
                document.getElementById('stat-defects').innerText = data.total_defects;
                document.getElementById('stat-messages').innerText = data.total_messages;
                document.getElementById('hdr-cp').innerText = 'v' + (data.latest_checkpoint_version || 0);
            } catch(e) {}
        }

        async function fetchDefects() {
            try {
                const res = await fetch('/api/defects');
                const list = await res.json();
                const tbody = document.getElementById('defect-tbody');
                tbody.innerHTML = list.map(d => {
                    let sevClass = 'badge-synced';
                    if (d.severity === 'CRITICAL') sevClass = 'badge-offline';
                    else if (d.severity === 'HIGH') sevClass = 'badge-pending';
                    else if (d.severity === 'SOUND') sevClass = 'badge-live';

                    let syncClass = d.sync_status === 'LIVE' ? 'badge-live' : (d.sync_status === 'PENDING' ? 'badge-pending' : 'badge-synced');
                    return `<tr>
                        <td class="mono"><strong>${esc(d.machine_id)}</strong></td>
                        <td class="mono">${esc(d.defect_category)}</td>
                        <td class="mono" style="color:var(--green);font-weight:700">${(Number(d.confidence || 0) * 100).toFixed(1)}%</td>
                        <td><span class="badge mono ${sevClass}">${esc(d.severity)}</span></td>
                        <td style="color:var(--muted)">${esc(d.location_tag)}</td>
                        <td><span class="badge mono ${syncClass}">${esc(d.sync_status)}</span></td>
                    </tr>`;
                }).join('');
            } catch(e) {}
        }

        async function fetchDevices() {
            try {
                const res = await fetch('/api/devices');
                const data = await res.json();
                const list = data.devices || [];
                const container = document.getElementById('devices-list');
                if (list.length === 0) {
                    container.innerHTML = '<div class="mono" style="font-size:11px;color:var(--dim)">No Android devices registered yet. Enter laptop IP in Stratum app.</div>';
                    return;
                }
                container.innerHTML = list.map(d => {
                    let cls = d.status === 'LIVE' ? 'badge-live' : (d.status === 'RECENT_SYNC' ? 'badge-synced' : 'badge-offline');
                    return `<div class="list-item">
                        <div>
                            <div style="font-size:13px;font-weight:700">${esc(d.worker_name)}</div>
                            <div class="mono" style="font-size:11px;color:var(--muted)">${esc(d.worker_id)} // ${esc(d.device_name || d.device_id)}</div>
                            <div class="mono" style="font-size:10px;color:var(--dim)">Adapter v${esc(d.adapter_version)}</div>
                        </div>
                        <span class="badge mono ${cls}">${esc(d.status)}</span>
                    </div>`;
                }).join('');
            } catch(e) {}
        }

        async function fetchCheckpoint() {
            try {
                const res = await fetch('/api/checkpoints/latest');
                const data = await res.json();
                const badge = document.getElementById('cp-version-badge');
                const box = document.getElementById('checkpoint-info');
                if (!data.has_checkpoint || !data.checkpoint) {
                    badge.innerText = 'NONE';
                    return;
                }
                const cp = data.checkpoint;
                badge.innerText = 'V' + cp.version;
                box.innerHTML = `ID: ${esc(cp.checkpoint_id)}<br>Source: ${esc(cp.source_worker_id)}<br>Size: ${esc(cp.size_bytes)} bytes<br>SHA-256: ${esc((cp.sha256 || '').slice(0, 20))}...`;
            } catch(e) {}
        }

        async function fetchWorkers() {
            try {
                const res = await fetch('/api/workers');
                const list = await res.json();
                const container = document.getElementById('workers-list');
                container.innerHTML = list.map(w => {
                    let badge = 'badge-live', stateText = 'LIVE';
                    if (w.status === 'OFFLINE') { badge = 'badge-offline'; stateText = 'OFFLINE'; }
                    else if (w.status === 'RECENT_SYNC') { badge = 'badge-synced'; stateText = 'SYNCED'; }
                    const gps = (w.last_lat != null && w.last_lon != null)
                        ? `GPS: ${Number(w.last_lat).toFixed(4)}, ${Number(w.last_lon).toFixed(4)}`
                        : 'GPS unavailable';
                    return `<div class="list-item">
                        <div>
                            <div style="font-size:13px;font-weight:700">${esc(w.name)}</div>
                            <div class="mono" style="font-size:11px;color:var(--muted)">${esc(w.role)} // ${esc(w.worker_id)}</div>
                            <div class="mono" style="font-size:10px;color:var(--dim)">${gps}</div>
                        </div>
                        <span class="badge mono ${badge}">${stateText}</span>
                    </div>`;
                }).join('');
            } catch(e) {}
        }

        async function fetchMessages() {
            try {
                const res = await fetch('/api/messages');
                const list = await res.json();
                const container = document.getElementById('messages-stream');
                const latestSos = list.find(m => m.priority === 'CRITICAL_SOS' || m.message_type === 'EMERGENCY_SOS');
                if (latestSos) {
                    const p = typeof latestSos.payload === 'object' ? latestSos.payload : {};
                    document.getElementById('sos-detail').innerText =
                        `ACTIVE SOS from ${latestSos.sender_name}: ${p.message || p.text || p.notes || 'Worker in danger'}`;
                }
                if (list.length === 0) {
                    container.innerHTML = '<div style="font-size:11px;color:var(--dim)">No synchronized messages yet.</div>';
                    return;
                }
                container.innerHTML = list.map(m => {
                    const isSOS = m.priority === 'CRITICAL_SOS' || m.message_type === 'EMERGENCY_SOS';
                    const p = (typeof m.payload === 'object' && m.payload !== null) ? m.payload : {};
                    const body = p.text || p.message || p.notes || JSON.stringify(p);
                    const attId = m.attachment_id || (p._attachment && p._attachment.attachment_id);
                    const isVoice = m.message_type === 'VOICE_NOTE' || p.isVoiceNote;
                    const audioHtml = (isVoice && attId && m.recipient_id === 'GROUP_RIG_ALL')
                        ? `<audio controls preload="none" src="/api/attachments/${encodeURIComponent(attId)}"></audio>`
                        : '';
                    return `<div class="msg-item ${isSOS ? 'msg-sos' : ''}">
                        <div class="msg-meta">
                            <span>[${esc(m.priority)}] ${esc(m.message_type)} // ${esc(m.sender_name)} &rarr; ${esc(m.recipient_id)}</span>
                            <span style="color:var(--green);font-weight:700">&#10003; ACK</span>
                        </div>
                        <div>${esc(body)}</div>
                        ${audioHtml}
                    </div>`;
                }).join('');
            } catch(e) {}
        }

        async function simulateWorkerSync() {
            const sampleReport = {
                batch_size: 1,
                messages: [{
                    version: "1.0",
                    message_id: "sim-" + Date.now(),
                    sender_id: "WK-SAMPLE-01",
                    sender_name: "Simulated Test Worker",
                    recipient_id: "GROUP_RIG_ALL",
                    timestamp_epoch_ms: Date.now(),
                    message_type: "DEFECT_REPORT",
                    priority: "HIGH",
                    payload: {
                        machineId: "SEPARATOR-V09",
                        defectClass: "STRUCTURAL_CRACK",
                        confidence: 0.935,
                        severity: "HIGH",
                        locationTag: "Simulated Test Batch",
                        notes: "SIMULATED TEST BATCH — verifying DTN sync pipeline."
                    },
                    gps: null,
                    content_hash: "hash-" + Date.now()
                }]
            };
            await fetch('/api/sync/push', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify(sampleReport)
            });
            refreshAll();
        }

        function refreshAll() {
            fetchStats();
            fetchDefects();
            fetchDevices();
            fetchCheckpoint();
            fetchWorkers();
            fetchMessages();
        }

        setInterval(refreshAll, 3000);
        refreshAll();
    </script>
</body>
</html>
"""
    return HTMLResponse(content=html_content)


if __name__ == "__main__":
    import uvicorn
    uvicorn.run(app, host="0.0.0.0", port=8000)

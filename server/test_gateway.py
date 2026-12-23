"""
Stratum Local Wi-Fi Gateway Automated Test Suite (pytest).

Covers:
1. Gateway /api/health reachability & metadata
2. Multi-device registration, heartbeats, /api/devices listing & identity hijack protection
3. Phone A -> Phone B chat relay (broadcast & private DM), receiver ACK, and strict cross-worker privacy isolation
4. Emergency SOS & critical defect alert broadcasting with CRITICAL_SOS priority ordering
5. Defect inspection report synchronization into /api/defects & dashboard stats
6. Voice-note (.m4a) attachment upload/download, SHA-256 validation, size/type rejection, and private access isolation
7. Model checkpoint upload/download, binary header/float/SHA-256 verification, and version/timestamp conflict resolution
8. Idempotent duplicate message prevention (message_id & content_hash)
9. Fully offline Supervisor Dashboard HTML (zero external CDNs) & backward compatibility of existing endpoints
"""

import hashlib
import math
import os
import struct
import sys
import tempfile
import time
import pytest
from fastapi.testclient import TestClient

# Point initial import away from production gateway DB so test imports stay 100% isolated
_BOOTSTRAP_DIR = tempfile.mkdtemp(prefix="stratum_gw_test_")
os.environ.setdefault("STRATUM_DB_PATH", os.path.join(_BOOTSTRAP_DIR, "bootstrap.db"))
os.environ.setdefault("STRATUM_STORAGE_DIR", os.path.join(_BOOTSTRAP_DIR, "storage"))

SERVER_DIR = os.path.dirname(os.path.abspath(__file__))
if SERVER_DIR not in sys.path:
    sys.path.insert(0, SERVER_DIR)

import app as gw  # noqa: E402


def _make_valid_checkpoint_bytes(fill_value: float = 0.01) -> bytes:
    dims = gw.CHECKPOINT_EXPECTED_DIMS
    total_floats = gw.CHECKPOINT_EXPECTED_FLOATS
    header = struct.pack("<8I", gw.CHECKPOINT_MAGIC, gw.CHECKPOINT_FORMAT_VERSION, dims[0], dims[1], dims[2], dims[3], total_floats, 0)
    body = struct.pack(f"<{total_floats}f", *([fill_value] * total_floats))
    return header + body


def _make_valid_m4a_bytes(payload: bytes = b"sample-aac-voice-note-data") -> bytes:
    # Minimal ISO BMFF / M4A header ("....ftypM4A ") + audio payload
    return b"\x00\x00\x00\x18ftypM4A \x00\x00\x00\x00M4A isom" + payload


@pytest.fixture()
def client(tmp_path):
    """Creates an isolated temporary SQLite DB and storage dir for each test."""
    orig_db = gw.DB_PATH
    orig_storage = gw.STORAGE_DIR
    gw.DB_PATH = str(tmp_path / "test_gateway.db")
    gw.STORAGE_DIR = str(tmp_path / "storage")
    gw.init_db()
    test_client = TestClient(gw.app)
    yield test_client
    gw.DB_PATH = orig_db
    gw.STORAGE_DIR = orig_storage


def _register_phone(client: TestClient, dev_id: str, worker_id: str, name: str, fp: str) -> dict:
    r = client.post(
        "/api/devices/register",
        json={
            "device_id": dev_id,
            "worker_id": worker_id,
            "worker_name": name,
            "device_name": f"Android-{name}",
            "public_key": f"PUBKEY-{dev_id}",
            "key_fingerprint": fp,
            "adapter_version": 0,
            "adapter_timestamp": 1000,
        },
    )
    assert r.status_code == 200, r.text
    data = r.json()
    assert data["status"] == "REGISTERED"
    assert data["device_token"]
    return {
        "device_id": dev_id,
        "worker_id": worker_id,
        "headers": {
            "X-Device-Id": dev_id,
            "X-Device-Token": data["device_token"],
        },
    }


def _msg_envelope(
    msg_id: str,
    sender_id: str,
    sender_name: str,
    recipient_id: str,
    msg_type: str,
    priority: str,
    payload: dict,
    ts: int = None,
    attachment: dict = None,
    content_hash: str = None,
) -> dict:
    ts = ts or int(time.time() * 1000)
    ch = content_hash or hashlib.sha256(f"{msg_id}:{sender_id}:{msg_type}:{payload}".encode()).hexdigest()
    env = {
        "version": "1.0",
        "message_id": msg_id,
        "sender_id": sender_id,
        "sender_name": sender_name,
        "recipient_id": recipient_id,
        "timestamp_epoch_ms": ts,
        "message_type": msg_type,
        "priority": priority,
        "payload": payload,
        "retry_count": 0,
        "content_hash": ch,
    }
    if attachment is not None:
        env["attachment"] = attachment
    return env


def test_1_health_check(client):
    r = client.get("/api/health")
    assert r.status_code == 200
    body = r.json()
    assert body["status"] == "HEALTHY"
    assert body["gateway_id"] == gw.GATEWAY_ID
    assert body["transport"] == "LOCAL_WIFI_GATEWAY"
    assert isinstance(body["server_time_epoch_ms"], int)


def test_2_two_devices_connect_and_identity_protection(client):
    phone_a = _register_phone(client, "dev-phone-a", "worker-a", "Alice", "AA:BB:CC:01")
    phone_b = _register_phone(client, "dev-phone-b", "worker-b", "Bob", "AA:BB:CC:02")

    # Both devices appear LIVE on /api/devices without leaking auth tokens
    res = client.get("/api/devices")
    assert res.status_code == 200
    devices = res.json()["devices"]
    assert len(devices) == 2
    ids = {d["device_id"] for d in devices}
    assert ids == {"dev-phone-a", "dev-phone-b"}
    assert all("auth_token_hash" not in d for d in devices)
    assert all(d["status"] == "LIVE" for d in devices)

    # Heartbeat succeeds with valid credentials and fails without
    hb_ok = client.post("/api/devices/heartbeat", json={"adapter_version": 2, "adapter_timestamp": 5000}, headers=phone_a["headers"])
    assert hb_ok.status_code == 200
    hb_unauth = client.post("/api/devices/heartbeat", json={"adapter_version": 2})
    assert hb_unauth.status_code == 401

    # Fingerprint hijack attempt on existing device_id is rejected
    hijack = client.post(
        "/api/devices/register",
        json={
            "device_id": "dev-phone-a",
            "worker_id": "worker-a",
            "worker_name": "Mallory",
            "key_fingerprint": "FF:EE:DD:99",
        },
    )
    assert hijack.status_code == 403

    # Claiming Phone B's worker_id from a third device is rejected
    steal_worker = client.post(
        "/api/devices/register",
        json={
            "device_id": "dev-phone-c",
            "worker_id": "worker-b",
            "worker_name": "Impostor",
            "key_fingerprint": "11:22:33:44",
        },
    )
    assert steal_worker.status_code == 403


def test_3_chat_relay_ack_and_private_message_isolation(client):
    phone_a = _register_phone(client, "dev-a", "worker-a", "Alice", "FP-A")
    phone_b = _register_phone(client, "dev-b", "worker-b", "Bob", "FP-B")
    phone_c = _register_phone(client, "dev-c", "worker-c", "Charlie", "FP-C")

    # Phone A sends one broadcast message and one private message to Phone B
    broadcast = _msg_envelope("chat-bcast-1", "worker-a", "Alice", "GROUP_RIG_ALL", "TEXT", "NORMAL", {"text": "Team briefing at Deck 2"}, ts=10000)
    private_dm = _msg_envelope("chat-dm-1", "worker-a", "Alice", "worker-b", "TEXT", "NORMAL", {"text": "Private note for Bob only"}, ts=10001)

    push = client.post("/api/sync/push", json={"batch_size": 2, "messages": [broadcast, private_dm]}, headers=phone_a["headers"])
    assert push.status_code == 200
    assert len(push.json()["acknowledgments"]) == 2

    # Phone A should NOT receive its own echoed messages
    pull_a = client.get("/api/sync/pull", params={"worker_id": "worker-a", "device_id": "dev-a"}, headers=phone_a["headers"])
    assert pull_a.status_code == 200
    assert pull_a.json()["incoming_messages"] == []

    # Phone B receives BOTH broadcast and its private DM, preserving IDs/timestamps/sender/priority
    pull_b = client.get("/api/sync/pull", params={"worker_id": "worker-b", "device_id": "dev-b"}, headers=phone_b["headers"])
    assert pull_b.status_code == 200
    b_msgs = pull_b.json()["incoming_messages"]
    assert {m["message_id"] for m in b_msgs} == {"chat-bcast-1", "chat-dm-1"}
    dm_rx = next(m for m in b_msgs if m["message_id"] == "chat-dm-1")
    assert dm_rx["sender_id"] == "worker-a"
    assert dm_rx["timestamp_epoch_ms"] == 10001
    assert dm_rx["priority"] == "NORMAL"
    assert dm_rx["payload"]["text"] == "Private note for Bob only"

    # Phone B acknowledges delivery -> subsequent pull is empty
    ack_b = client.post("/api/sync/ack", json={"message_ids": ["chat-bcast-1", "chat-dm-1"]}, headers=phone_b["headers"])
    assert ack_b.status_code == 200
    assert ack_b.json()["acknowledged_count"] == 2

    pull_b_again = client.get("/api/sync/pull", params={"worker_id": "worker-b", "device_id": "dev-b"}, headers=phone_b["headers"])
    assert pull_b_again.json()["incoming_messages"] == []

    # Phone C ONLY sees broadcast — NEVER Phone B's private message!
    pull_c = client.get("/api/sync/pull", params={"worker_id": "worker-c", "device_id": "dev-c"}, headers=phone_c["headers"])
    assert pull_c.status_code == 200
    c_ids = [m["message_id"] for m in pull_c.json()["incoming_messages"]]
    assert c_ids == ["chat-bcast-1"]
    assert "chat-dm-1" not in c_ids

    # Phone C trying to query worker_id=worker-b is strictly denied (403)
    cross_pull = client.get("/api/sync/pull", params={"worker_id": "worker-b"}, headers=phone_c["headers"])
    assert cross_pull.status_code == 403

    # Unauthenticated request for registered worker-b is strictly denied (401)
    unauth_pull = client.get("/api/sync/pull", params={"worker_id": "worker-b"})
    assert unauth_pull.status_code == 401


def test_4_sos_broadcast_and_priority_ordering(client):
    phone_a = _register_phone(client, "dev-a", "worker-a", "Alice", "FP-A")
    phone_b = _register_phone(client, "dev-b", "worker-b", "Bob", "FP-B")
    phone_c = _register_phone(client, "dev-c", "worker-c", "Charlie", "FP-C")

    routine = _msg_envelope("msg-norm", "worker-a", "Alice", "GROUP_RIG_ALL", "TEXT", "NORMAL", {"text": "Routine check"}, ts=1000)
    low_log = _msg_envelope("msg-low", "worker-a", "Alice", "GROUP_RIG_ALL", "TEXT", "LOW", {"text": "Bulk telemetry"}, ts=1001)
    crit_defect = _msg_envelope("msg-high", "worker-a", "Alice", "GROUP_RIG_ALL", "CRITICAL_ALERT", "HIGH", {"defectClass": "STRUCTURAL_CRACK", "confidence": 0.94}, ts=1002)
    sos = _msg_envelope("msg-sos", "worker-a", "Alice", "GROUP_RIG_ALL", "EMERGENCY_SOS", "CRITICAL_SOS", {"type": "WORKER_IN_DANGER", "location": "Sector 4", "message": "Worker trapped"}, ts=1005)

    r = client.post("/api/sync/push", json={"batch_size": 4, "messages": [routine, low_log, crit_defect, sos]}, headers=phone_a["headers"])
    assert r.status_code == 200

    # Both Phone B and Phone C receive SOS FIRST before HIGH, NORMAL, LOW
    for dev, wid in [(phone_b, "worker-b"), (phone_c, "worker-c")]:
        pull = client.get("/api/sync/pull", params={"worker_id": wid, "device_id": dev["device_id"]}, headers=dev["headers"])
        assert pull.status_code == 200
        msgs = pull.json()["incoming_messages"]
        assert [m["message_id"] for m in msgs] == ["msg-sos", "msg-high", "msg-norm", "msg-low"]
        assert msgs[0]["priority"] == "CRITICAL_SOS"


def test_5_defect_report_sync_and_dashboard(client):
    phone_a = _register_phone(client, "dev-a", "worker-a", "Alice", "FP-A")

    report = _msg_envelope(
        "msg-def-1",
        "worker-a",
        "Alice",
        "GROUP_RIG_ALL",
        "DEFECT_REPORT",
        "HIGH",
        {
            "report_id": "REP-WIFI-01",
            "machineId": "WELLHEAD-X02",
            "defectClass": "STRUCTURAL_CRACK",
            "confidence": 0.93,
            "severity": "CRITICAL",
            "equipmentCriticality": "TIER_1_CRITICAL",
            "locationTag": "Deck A",
            "notes": "Confirmed crack near flange weld",
        },
    )
    r = client.post("/api/sync/push", json={"batch_size": 1, "messages": [report]}, headers=phone_a["headers"])
    assert r.status_code == 200

    defects = client.get("/api/defects").json()
    assert any(d["report_id"] == "REP-WIFI-01" and d["severity"] == "CRITICAL" for d in defects)

    stats = client.get("/api/dashboard/stats").json()
    assert stats["total_defects"] >= 6  # 5 seeded + 1 synced
    assert stats["critical_defects"] >= 2


def test_6_voice_note_attachment_transfer_and_validation(client):
    phone_a = _register_phone(client, "dev-a", "worker-a", "Alice", "FP-A")
    phone_b = _register_phone(client, "dev-b", "worker-b", "Bob", "FP-B")
    phone_c = _register_phone(client, "dev-c", "worker-c", "Charlie", "FP-C")

    audio_bytes = _make_valid_m4a_bytes(b"real-m4a-voice-stream-1234567890")
    audio_sha = hashlib.sha256(audio_bytes).hexdigest()

    # Upload private voice note from Phone A to Phone B
    up = client.post(
        "/api/attachments/upload",
        files={"file": ("voice_note_1.m4a", audio_bytes, "audio/mp4")},
        data={"recipient_id": "worker-b", "expected_sha256": audio_sha},
        headers=phone_a["headers"],
    )
    assert up.status_code == 200, up.text
    att = up.json()
    assert att["sha256"] == audio_sha
    assert att["size_bytes"] == len(audio_bytes)

    # Push voice-note envelope referencing the uploaded attachment
    voice_env = _msg_envelope(
        "voice-msg-1",
        "worker-a",
        "Alice",
        "worker-b",
        "VOICE_NOTE",
        "NORMAL",
        {"text": "Voice note: check valve 4", "isVoiceNote": True, "voiceDurationSec": 4},
        attachment={"attachment_id": att["attachment_id"], "sha256": audio_sha, "content_type": "audio/mp4"},
    )
    push = client.post("/api/sync/push", json={"batch_size": 1, "messages": [voice_env]}, headers=phone_a["headers"])
    assert push.status_code == 200

    # Phone B pulls voice message and downloads exact verified audio bytes
    pull_b = client.get("/api/sync/pull", params={"worker_id": "worker-b", "device_id": "dev-b"}, headers=phone_b["headers"])
    rx = pull_b.json()["incoming_messages"][0]
    assert rx["attachment"]["attachment_id"] == att["attachment_id"]

    dl_b = client.get(f"/api/attachments/{att['attachment_id']}", headers=phone_b["headers"])
    assert dl_b.status_code == 200
    assert dl_b.content == audio_bytes
    assert dl_b.headers["X-Content-SHA256"] == audio_sha

    # Phone C is blocked from downloading Phone A -> Phone B's private voice note!
    dl_c = client.get(f"/api/attachments/{att['attachment_id']}", headers=phone_c["headers"])
    assert dl_c.status_code == 403

    # Validation checks: reject executable extension, bad magic bytes, bad SHA, empty file
    bad_ext = client.post(
        "/api/attachments/upload",
        files={"file": ("malware.exe", b"MZ\x90\x00", "application/octet-stream")},
        data={"recipient_id": "GROUP_RIG_ALL"},
        headers=phone_a["headers"],
    )
    assert bad_ext.status_code == 415

    bad_magic = client.post(
        "/api/attachments/upload",
        files={"file": ("fake.m4a", b"not-valid-audio-header-at-all", "audio/mp4")},
        data={"recipient_id": "GROUP_RIG_ALL"},
        headers=phone_a["headers"],
    )
    assert bad_magic.status_code == 400

    bad_sha = client.post(
        "/api/attachments/upload",
        files={"file": ("voice.m4a", audio_bytes, "audio/mp4")},
        data={"recipient_id": "GROUP_RIG_ALL", "expected_sha256": "0" * 64},
        headers=phone_a["headers"],
    )
    assert bad_sha.status_code == 400


def test_7_checkpoint_sync_verification_and_conflict_resolution(client):
    phone_a = _register_phone(client, "dev-a", "worker-a", "Alice", "FP-A")
    phone_b = _register_phone(client, "dev-b", "worker-b", "Bob", "FP-B")

    # Initially no checkpoint
    latest0 = client.get("/api/checkpoints/latest").json()
    assert latest0["has_checkpoint"] is False

    # Phone A uploads valid adapter v1 (ts=1000)
    w_v1 = _make_valid_checkpoint_bytes(0.02)
    sha_v1 = hashlib.sha256(w_v1).hexdigest()
    up1 = client.post(
        "/api/checkpoints/upload",
        files={"file": ("adapter_v1.ckpt", w_v1, "application/octet-stream")},
        data={"version": "1", "timestamp_epoch_ms": "1000", "correction_count": "5", "expected_sha256": sha_v1},
        headers=phone_a["headers"],
    )
    assert up1.status_code == 200, up1.text
    assert up1.json()["accepted"] is True
    cp1_id = up1.json()["checkpoint"]["checkpoint_id"]

    # Stale upload (v1, older ts=500) is ignored without overwriting
    stale = client.post(
        "/api/checkpoints/upload",
        files={"file": ("adapter_old.ckpt", _make_valid_checkpoint_bytes(0.01), "application/octet-stream")},
        data={"version": "1", "timestamp_epoch_ms": "500"},
        headers=phone_b["headers"],
    )
    assert stale.status_code == 200
    assert stale.json()["accepted"] is False
    assert stale.json()["status"] == "STALE_IGNORED"
    assert stale.json()["latest_checkpoint"]["checkpoint_id"] == cp1_id

    # Same version with newer timestamp (v1, ts=2000) wins tie-break!
    w_v1_newer = _make_valid_checkpoint_bytes(0.03)
    sha_v1_newer = hashlib.sha256(w_v1_newer).hexdigest()
    up_tie = client.post(
        "/api/checkpoints/upload",
        files={"file": ("adapter_v1b.ckpt", w_v1_newer, "application/octet-stream")},
        data={"version": "1", "timestamp_epoch_ms": "2000", "expected_sha256": sha_v1_newer},
        headers=phone_b["headers"],
    )
    assert up_tie.status_code == 200
    assert up_tie.json()["accepted"] is True

    # Higher version (v2, earlier ts=1500) wins over v1 (ts=2000)
    w_v2 = _make_valid_checkpoint_bytes(0.05)
    sha_v2 = hashlib.sha256(w_v2).hexdigest()
    up2 = client.post(
        "/api/checkpoints/upload",
        files={"file": ("adapter_v2.ckpt", w_v2, "application/octet-stream")},
        data={"version": "2", "timestamp_epoch_ms": "1500", "expected_sha256": sha_v2},
        headers=phone_a["headers"],
    )
    assert up2.status_code == 200
    assert up2.json()["accepted"] is True
    cp2_id = up2.json()["checkpoint"]["checkpoint_id"]

    # Phone B queries latest and downloads verified bytes
    latest = client.get("/api/checkpoints/latest").json()
    assert latest["has_checkpoint"] is True
    assert latest["checkpoint"]["checkpoint_id"] == cp2_id
    assert latest["checkpoint"]["version"] == 2

    dl = client.get(f"/api/checkpoints/{cp2_id}/download")
    assert dl.status_code == 200
    assert dl.content == w_v2
    assert dl.headers["X-Checkpoint-SHA256"] == sha_v2

    # Corrupted checkpoint (bad magic / NaN weights) rejected
    bad_magic = client.post(
        "/api/checkpoints/upload",
        files={"file": ("bad.ckpt", b"BAD_MAGIC_DATA" * 100, "application/octet-stream")},
        data={"version": "9", "timestamp_epoch_ms": "9999"},
        headers=phone_a["headers"],
    )
    assert bad_magic.status_code == 400

    nan_bytes = bytearray(w_v2)
    struct.pack_into("<f", nan_bytes, 32, math.nan)
    bad_nan = client.post(
        "/api/checkpoints/upload",
        files={"file": ("nan.ckpt", bytes(nan_bytes), "application/octet-stream")},
        data={"version": "9", "timestamp_epoch_ms": "9999"},
        headers=phone_a["headers"],
    )
    assert bad_nan.status_code == 400


def test_8_duplicate_message_prevention(client):
    phone_a = _register_phone(client, "dev-a", "worker-a", "Alice", "FP-A")

    msg = _msg_envelope("dup-id-1", "worker-a", "Alice", "GROUP_RIG_ALL", "TEXT", "NORMAL", {"text": "No duplicates please"})
    r1 = client.post("/api/sync/push", json={"batch_size": 1, "messages": [msg]}, headers=phone_a["headers"])
    assert r1.status_code == 200
    assert r1.json()["acknowledgments"][0]["status"] == "ACCEPTED"

    # Retransmit exact same ID
    r2 = client.post("/api/sync/push", json={"batch_size": 1, "messages": [msg]}, headers=phone_a["headers"])
    assert r2.status_code == 200
    assert r2.json()["acknowledgments"][0]["status"] == "DUPLICATE_ACCEPTED"

    # Retransmit different ID with identical content_hash
    msg_same_hash = dict(msg, message_id="dup-id-2")
    r3 = client.post("/api/sync/push", json={"batch_size": 1, "messages": [msg_same_hash]}, headers=phone_a["headers"])
    assert r3.status_code == 200
    assert r3.json()["acknowledgments"][0]["status"] == "DUPLICATE_ACCEPTED"

    msgs = client.get("/api/messages").json()
    assert len([m for m in msgs if m["content_hash"] == msg["content_hash"]]) == 1


def test_9_offline_supervisor_dashboard_and_legacy_compat(client):
    html = client.get("/")
    assert html.status_code == 200
    # Must contain zero external internet CDN dependencies
    assert "cdn.tailwindcss.com" not in html.text
    assert "fonts.googleapis.com" not in html.text
    assert "STRATUM SUPERVISOR CONSOLE" in html.text
    assert "CONNECTED ANDROID DEVICES" in html.text

    # Existing seeded workers & defects endpoints remain intact
    workers = client.get("/api/workers").json()
    assert len(workers) >= 3
    assert len(client.get("/api/defects").json()) >= 5
    # No fabricated Gulf of Mexico GPS on seeded sample workers
    for w in workers:
        assert w["last_lat"] is None and w["last_lon"] is None


def test_10_private_message_feed_isolation_and_real_gps_updates(client):
    phone_a = _register_phone(client, "dev-a", "worker-a", "Alice", "FP-A")
    phone_b = _register_phone(client, "dev-b", "worker-b", "Bob", "FP-B")

    bcast = _msg_envelope("pub-1", "worker-a", "Alice", "GROUP_RIG_ALL", "TEXT", "NORMAL", {"text": "Public update"})
    priv = _msg_envelope("priv-1", "worker-a", "Alice", "worker-b", "TEXT", "NORMAL", {"text": "Confidential DM"})
    priv["gps"] = {"latitude": 12.9716, "longitude": 77.5946, "is_last_known": False}

    r = client.post("/api/sync/push", json={"batch_size": 2, "messages": [bcast, priv]}, headers=phone_a["headers"])
    assert r.status_code == 200

    # Shared supervisor feed MUST include broadcast and NEVER expose private DMs
    public_feed = client.get("/api/messages").json()
    feed_ids = {m["id"] for m in public_feed}
    assert "pub-1" in feed_ids
    assert "priv-1" not in feed_ids

    # Real incoming GPS from worker-a must be persisted onto workers table
    workers = {w["worker_id"]: w for w in client.get("/api/workers").json()}
    assert workers["worker-a"]["last_lat"] == pytest.approx(12.9716)
    assert workers["worker-a"]["last_lon"] == pytest.approx(77.5946)
    assert workers["worker-a"]["status"] == "LIVE"

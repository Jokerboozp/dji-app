import asyncio
from types import SimpleNamespace

import pytest
from fastapi.testclient import TestClient

from app.config import Settings
from app.livekit_service import LiveKitMediaService, validate_device_id
from app.main import app

AUTH = {"X-FireOps-Key": "fireops-dev-media-key"}


def test_healthz():
    with TestClient(app) as client:
        response = client.get("/healthz")
    assert response.status_code == 200
    assert response.json()["ok"] is True


def test_provision_requires_key():
    with TestClient(app) as client:
        response = client.get("/v1/media/devices/RC-TEST-001/provision")
    assert response.status_code == 401


def test_device_id_rejects_path_and_command_injection():
    for value in ("../admin", "RC TEST", "x", "RC;DROP"):
        try:
            validate_device_id(value)
        except ValueError:
            pass
        else:
            raise AssertionError(f"accepted invalid device id: {value}")
    assert validate_device_id("RC_TEST-001") == "RC_TEST-001"


@pytest.mark.asyncio
async def test_console_tokens_use_separate_rooms():
    service = LiveKitMediaService(Settings())
    viewer = service.console_token("RC-TEST-001", microphone=False)
    microphone = service.console_token("RC-TEST-001", microphone=True)
    assert viewer["room"] == "fireops-video-rc-test-001"
    assert microphone["room"] == "fireops-audio-rc-test-001"
    assert viewer["token"] != microphone["token"]
    assert service.console_token("RC-TEST-001", microphone=False)["token"] != viewer["token"]
    await service.close()


@pytest.mark.asyncio
async def test_provision_uses_public_rtmp_host():
    service = LiveKitMediaService(Settings(rtmp_public_base_url="rtmp://media.example.com:1935/live"))
    service._ingress_by_device["RC-TEST-001"] = SimpleNamespace(stream_key="secret-key")
    provision = await service.provision("RC-TEST-001")
    assert provision["rtmpUrl"] == "rtmp://media.example.com:1935/live/secret-key"
    assert provision["audioRoom"] != provision["videoRoom"]
    await service.close()


def test_ack_endpoint_returns_latest_ack():
    with TestClient(app) as client:
        client.app.state.mqtt._acks["req-1"] = {
            "reqId": "req-1", "state": "COMPLETED", "accepted": True
        }
        response = client.get("/v1/media/commands/req-1/ack", headers=AUTH)
    assert response.status_code == 200
    assert response.json()["state"] == "COMPLETED"


def test_invalid_device_id_returns_400():
    with TestClient(app) as client:
        response = client.post("/v1/media/devices/RC;DROP/console-token", headers=AUTH)
    assert response.status_code == 400


def test_command_without_mqtt_returns_503():
    with TestClient(app) as client:
        response = client.post(
            "/v1/media/devices/RC-TEST-001/audio-command", headers=AUTH, json={"action": "STOP"}
        )
    assert response.status_code == 503

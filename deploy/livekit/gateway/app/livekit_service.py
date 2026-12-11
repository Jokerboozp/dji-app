import asyncio
import re
import time
from datetime import timedelta
from pathlib import Path
from typing import Any
from uuid import uuid4

from livekit import api
from livekit.protocol.egress import (
    EncodedFileOutput,
    EncodedFileType,
    RoomCompositeEgressRequest,
    StopEgressRequest,
)
from livekit.protocol.ingress import CreateIngressRequest, IngressInput, ListIngressRequest
from livekit.protocol.room import ListParticipantsRequest

from .config import Settings

DEVICE_PATTERN = re.compile(r"^[A-Za-z0-9_-]{3,128}$")


def validate_device_id(device_id: str) -> str:
    if not DEVICE_PATTERN.fullmatch(device_id):
        raise ValueError("deviceId must be 3-128 characters: letters, digits, _ or -")
    return device_id


class LiveKitMediaService:
    def __init__(self, settings: Settings):
        self.settings = settings
        self.api = api.LiveKitAPI(
            url=settings.livekit_internal_url,
            api_key=settings.livekit_api_key,
            api_secret=settings.livekit_api_secret,
        )
        self._ingress_lock = asyncio.Lock()
        self._ingress_by_device: dict[str, Any] = {}
        self._recordings: dict[str, dict[str, Any]] = {}

    @staticmethod
    def rooms(device_id: str) -> tuple[str, str]:
        safe = validate_device_id(device_id).lower()
        return f"fireops-audio-{safe}", f"fireops-video-{safe}"

    def _token(
        self,
        device_id: str,
        room: str,
        *,
        publish: bool,
        identity_prefix: str,
        unique: bool = False,
    ) -> str:
        suffix = f"-{uuid4().hex[:10]}" if unique else ""
        return (
            api.AccessToken(self.settings.livekit_api_key, self.settings.livekit_api_secret)
            .with_identity(f"{identity_prefix}-{device_id}{suffix}")
            .with_name(identity_prefix)
            .with_grants(
                api.VideoGrants(
                    room_join=True,
                    room=room,
                    can_publish=publish,
                    can_subscribe=not publish,
                    can_publish_data=True,
                )
            )
            .with_ttl(timedelta(hours=12))
            .to_jwt()
        )

    async def provision(self, device_id: str) -> dict[str, Any]:
        audio_room, video_room = self.rooms(device_id)
        ingress = await self._ensure_ingress(device_id, video_room)
        rtmp_base = self.settings.rtmp_public_base_url.rstrip("/")
        return {
            "deviceId": device_id,
            "liveKitUrl": self.settings.livekit_public_url,
            "audioRoom": audio_room,
            "audioToken": self._token(device_id, audio_room, publish=False, identity_prefix="rc"),
            "videoRoom": video_room,
            "rtmpUrl": f"{rtmp_base}/{ingress.stream_key}",
            "viewerUrl": f"{self.settings.console_public_url}?deviceId={device_id}",
            "recordingEnabled": self.settings.recording_enabled,
        }

    async def _ensure_ingress(self, device_id: str, video_room: str):
        if device_id in self._ingress_by_device:
            return self._ingress_by_device[device_id]
        async with self._ingress_lock:
            if device_id in self._ingress_by_device:
                return self._ingress_by_device[device_id]
            name = f"fireops-{device_id.lower()}"
            existing = await self.api.ingress.list_ingress(ListIngressRequest())
            ingress = next((item for item in existing.items if item.name == name), None)
            if ingress is None:
                ingress = await self.api.ingress.create_ingress(
                    CreateIngressRequest(
                        input_type=IngressInput.RTMP_INPUT,
                        name=name,
                        room_name=video_room,
                        participant_identity=f"drone-{device_id}",
                        participant_name=f"Drone {device_id}",
                        enable_transcoding=True,
                    )
                )
            self._ingress_by_device[device_id] = ingress
            return ingress

    def console_token(self, device_id: str, *, microphone: bool) -> dict[str, Any]:
        audio_room, video_room = self.rooms(device_id)
        room = audio_room if microphone else video_room
        return {
            "url": self.settings.livekit_public_url,
            "room": room,
            "token": self._token(
                device_id,
                room,
                publish=microphone,
                identity_prefix="command-mic" if microphone else "command-viewer",
                unique=True,
            ),
        }

    async def start_recording(self, device_id: str) -> dict[str, Any]:
        if not self.settings.recording_enabled:
            raise RuntimeError("recording is disabled")
        current = self._recordings.get(device_id)
        if current and current.get("status") == "RECORDING":
            return current
        _, video_room = self.rooms(device_id)
        path = Path(self.settings.recordings_dir) / video_room
        path.mkdir(parents=True, exist_ok=True)
        output = path / f"{int(time.time())}.mp4"
        request = RoomCompositeEgressRequest(
            room_name=video_room,
            layout="speaker",
            file_outputs=[
                EncodedFileOutput(
                    file_type=EncodedFileType.MP4,
                    filepath=str(output),
                )
            ]
        )
        result = None
        for attempt in range(6):
            try:
                result = await self.api.egress.start_room_composite_egress(request)
                break
            except Exception as exc:
                # RTMP start and room creation are asynchronous; retry only a missing room.
                message = str(exc).lower()
                room_missing = "not_found" in message or "not found" in message or "404" in message
                if not room_missing or attempt == 5:
                    raise
                await asyncio.sleep(1.5 * (attempt + 1))
        assert result is not None
        current = {
            "deviceId": device_id,
            "egressId": result.egress_id,
            "status": "RECORDING",
            "file": str(output),
            "startedAt": int(time.time() * 1000),
        }
        self._recordings[device_id] = current
        return current

    async def stop_recording(self, device_id: str) -> dict[str, Any]:
        current = self._recordings.get(device_id)
        if not current:
            return {"deviceId": device_id, "status": "NOT_RECORDING"}
        await self.api.egress.stop_egress(StopEgressRequest(egress_id=current["egressId"]))
        current["status"] = "STOPPED"
        current["stoppedAt"] = int(time.time() * 1000)
        return current

    def recording_status(self, device_id: str) -> dict[str, Any]:
        return self._recordings.get(device_id, {"deviceId": device_id, "status": "NOT_RECORDING"})

    async def health(self, device_id: str) -> dict[str, Any]:
        _, video_room = self.rooms(device_id)
        publisher_online = False
        track_count = 0
        error = None
        try:
            response = await self.api.room.list_participants(ListParticipantsRequest(room=video_room))
            for participant in response.participants:
                if participant.identity == f"drone-{device_id}":
                    publisher_online = True
                    track_count = len(participant.tracks)
        except Exception as exc:  # LiveKit returns Twirp errors for a room not created yet.
            error = str(exc)
        return {
            "deviceId": device_id,
            "publisherOnline": publisher_online,
            "publishedTrackCount": track_count,
            "recording": self.recording_status(device_id),
            "liveKitError": error,
            "checkedAt": int(time.time() * 1000),
        }

    async def close(self) -> None:
        await self.api.aclose()

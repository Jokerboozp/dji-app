import hmac
from contextlib import asynccontextmanager
from pathlib import Path
from typing import Literal

from fastapi import Depends, FastAPI, Header, HTTPException, Request
from fastapi.responses import FileResponse, JSONResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, Field

from .config import get_settings
from .livekit_service import LiveKitMediaService, validate_device_id
from .mqtt_bridge import MqttCommandBridge

STATIC_DIR = Path(__file__).parent / "static"


@asynccontextmanager
async def lifespan(app: FastAPI):
    settings = get_settings()
    app.state.media = LiveKitMediaService(settings)
    app.state.mqtt = MqttCommandBridge(settings)
    await app.state.mqtt.start()
    try:
        yield
    finally:
        await app.state.mqtt.stop()
        await app.state.media.close()


app = FastAPI(title="FireOps Media Gateway", version="1.0.0", lifespan=lifespan)
app.mount("/assets", StaticFiles(directory=STATIC_DIR), name="assets")


@app.exception_handler(ValueError)
async def invalid_input(_: Request, exc: ValueError):
    return JSONResponse(status_code=400, content={"detail": str(exc)})


@app.exception_handler(RuntimeError)
async def dependency_unavailable(_: Request, exc: RuntimeError):
    return JSONResponse(status_code=503, content={"detail": str(exc)})


def authenticated(x_fireops_key: str = Header(default="")) -> None:
    expected = get_settings().fireops_media_api_key
    if not expected or not hmac.compare_digest(x_fireops_key, expected):
        raise HTTPException(status_code=401, detail="invalid X-FireOps-Key")


def media(request: Request) -> LiveKitMediaService:
    return request.app.state.media


class AudioCommand(BaseModel):
    action: Literal["TTS", "PLAY_URL", "RTC_START", "RTC_STOP", "STOP", "VOLUME", "PLAY_MODE"]
    text: str | None = Field(default=None, max_length=500)
    url: str | None = None
    sha256: str | None = Field(default=None, pattern=r"^[a-fA-F0-9]{64}$")
    volume: int | None = Field(default=None, ge=0, le=100)
    loop: bool | None = None
    orderId: str | None = None


class LiveCommand(BaseModel):
    action: Literal["START", "STOP", "RECONNECT", "SET_QUALITY", "CAMERA_CYCLE"]
    orderId: str | None = None
    qualityCode: int | None = Field(default=None, ge=1, le=3)


@app.get("/healthz")
async def healthz(request: Request):
    return {"ok": True, "mqttConnected": request.app.state.mqtt.connected}


@app.get("/console/", include_in_schema=False)
async def console():
    return FileResponse(STATIC_DIR / "index.html")


@app.get("/v1/media/devices/{device_id}/provision", dependencies=[Depends(authenticated)])
async def provision(device_id: str, service: LiveKitMediaService = Depends(media)):
    try:
        return await service.provision(validate_device_id(device_id))
    except ValueError as exc:
        raise HTTPException(400, str(exc)) from exc


@app.post("/v1/media/devices/{device_id}/console-token", dependencies=[Depends(authenticated)])
async def console_token(device_id: str, microphone: bool = False, service: LiveKitMediaService = Depends(media)):
    return service.console_token(validate_device_id(device_id), microphone=microphone)


@app.post("/v1/media/devices/{device_id}/recording/start", dependencies=[Depends(authenticated)])
async def start_recording(device_id: str, service: LiveKitMediaService = Depends(media)):
    return await service.start_recording(validate_device_id(device_id))


@app.post("/v1/media/devices/{device_id}/recording/stop", dependencies=[Depends(authenticated)])
async def stop_recording(device_id: str, service: LiveKitMediaService = Depends(media)):
    return await service.stop_recording(validate_device_id(device_id))


@app.get("/v1/media/devices/{device_id}/recording", dependencies=[Depends(authenticated)])
async def recording(device_id: str, service: LiveKitMediaService = Depends(media)):
    return service.recording_status(validate_device_id(device_id))


@app.get("/v1/media/devices/{device_id}/health", dependencies=[Depends(authenticated)])
async def media_health(device_id: str, service: LiveKitMediaService = Depends(media)):
    return await service.health(validate_device_id(device_id))


@app.post("/v1/media/devices/{device_id}/audio-command", dependencies=[Depends(authenticated)])
async def audio_command(device_id: str, command: AudioCommand, request: Request):
    return await request.app.state.mqtt.send(
        validate_device_id(device_id), live=False, action=command.action,
        fields=command.model_dump(exclude={"action"}),
    )


@app.post("/v1/media/devices/{device_id}/live-command", dependencies=[Depends(authenticated)])
async def live_command(device_id: str, command: LiveCommand, request: Request):
    return await request.app.state.mqtt.send(
        validate_device_id(device_id), live=True, action=command.action,
        fields=command.model_dump(exclude={"action"}),
    )


@app.get("/v1/media/commands/{req_id}/ack", dependencies=[Depends(authenticated)])
async def command_ack(req_id: str, request: Request):
    ack = request.app.state.mqtt.ack(req_id)
    if ack is None:
        raise HTTPException(404, "ACK not received yet")
    return ack

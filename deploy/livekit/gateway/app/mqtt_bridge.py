import asyncio
import json
import logging
import ssl
import time
import uuid
from collections import OrderedDict
from contextlib import suppress
from typing import Any

import aiomqtt

from .config import Settings

log = logging.getLogger(__name__)


class MqttCommandBridge:
    def __init__(self, settings: Settings):
        self.settings = settings
        self._acks: OrderedDict[str, dict[str, Any]] = OrderedDict()
        self._listener_task: asyncio.Task | None = None
        self.connected = False

    def _client(self) -> aiomqtt.Client:
        tls_context = ssl.create_default_context() if self.settings.mqtt_tls else None
        return aiomqtt.Client(
            hostname=self.settings.mqtt_host,
            port=self.settings.mqtt_port,
            username=self.settings.mqtt_username or None,
            password=self.settings.mqtt_password or None,
            tls_context=tls_context,
            identifier=f"fireops-media-{uuid.uuid4().hex[:10]}",
        )

    async def start(self) -> None:
        if self.settings.mqtt_host:
            self._listener_task = asyncio.create_task(self._listen_forever(), name="fireops-mqtt-acks")

    async def stop(self) -> None:
        if self._listener_task:
            self._listener_task.cancel()
            with suppress(asyncio.CancelledError):
                await self._listener_task

    async def _listen_forever(self) -> None:
        while True:
            try:
                async with self._client() as client:
                    await client.subscribe("uav/+/audio/ack", qos=1)
                    await client.subscribe("uav/+/live/ack", qos=1)
                    self.connected = True
                    async for message in client.messages:
                        try:
                            payload = json.loads(message.payload.decode("utf-8"))
                            req_id = str(payload["reqId"])
                            payload["topic"] = message.topic.value
                            payload["receivedAt"] = int(time.time() * 1000)
                            self._acks[req_id] = payload
                            self._acks.move_to_end(req_id)
                            while len(self._acks) > 2000:
                                self._acks.popitem(last=False)
                        except (ValueError, KeyError, UnicodeDecodeError):
                            log.warning("Ignoring malformed media ACK", exc_info=True)
            except asyncio.CancelledError:
                raise
            except Exception:
                self.connected = False
                log.exception("EMQX ACK listener disconnected; retrying in 3 seconds")
                await asyncio.sleep(3)

    async def send(self, device_id: str, *, live: bool, action: str, fields: dict[str, Any]) -> dict[str, Any]:
        if not self.settings.mqtt_host:
            raise RuntimeError("MQTT_HOST is not configured")
        req_id = uuid.uuid4().hex
        kind = "live" if live else "audio"
        payload = {
            "reqId": req_id,
            "ts": int(time.time() * 1000),
            "action": action,
            **{key: value for key, value in fields.items() if value is not None},
        }
        async with self._client() as client:
            await client.publish(f"uav/{device_id}/{kind}/cmd", json.dumps(payload), qos=1)
        return {"reqId": req_id, "topic": f"uav/{device_id}/{kind}/cmd", "payload": payload}

    def ack(self, req_id: str) -> dict[str, Any] | None:
        return self._acks.get(req_id)

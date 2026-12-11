from functools import lru_cache

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", extra="ignore")

    livekit_api_key: str = "devkey"
    livekit_api_secret: str = "devsecretdevsecretdevsecretdevsecret"
    livekit_internal_url: str = "ws://localhost:7880"
    livekit_public_url: str = "ws://localhost:7880"
    rtmp_public_base_url: str = "rtmp://localhost:1935/live"
    fireops_media_api_key: str = "fireops-dev-media-key"
    console_public_url: str = "http://localhost:8090/console/"
    mqtt_host: str = ""
    mqtt_port: int = 8883
    mqtt_username: str = ""
    mqtt_password: str = ""
    mqtt_tls: bool = True
    recording_enabled: bool = True
    recordings_dir: str = "/recordings"


@lru_cache
def get_settings() -> Settings:
    return Settings()

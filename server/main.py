import json
import os
import time

from fastapi import FastAPI, Header, HTTPException, Query
from fastapi.middleware.cors import CORSMiddleware

app = FastAPI(title="aljesi-bridge")
app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_methods=["*"],
    allow_headers=["*"],
)

ADMIN = os.environ.get("ADMIN_KEY", "change-me")
DB = os.environ.get("DB_PATH", "/tmp/profiles.json")

DEFAULT = {
    "gain": 1.35,
    "max_step": 170,
    "fire_x": 0.62,
    "fire_y": 0.52,
    "recoil_px": 14,
    "cooldown": 260,
    "frame_ms": 110,
    "version": 1,
}


def load():
    try:
        with open(DB, "r", encoding="utf-8") as f:
            return json.load(f)
    except Exception:
        return {}


def save(data):
    try:
        with open(DB, "w", encoding="utf-8") as f:
            json.dump(data, f)
    except Exception:
        pass


@app.get("/")
def root():
    return {"ok": True, "service": "aljesi-bridge", "ts": int(time.time())}


@app.get("/v1/config")
def config(device: str = Query("default")):
    profile = load().get(device, {})
    merged = {**DEFAULT, **profile}
    merged["version"] = int(time.time())
    merged["device"] = device
    return merged


@app.get("/v1/version")
def version():
    return {"version": DEFAULT["version"], "min_app": 1}


@app.post("/v1/config/{device}")
def put_config(device: str, payload: dict, x_key: str = Header(default="")):
    if x_key != ADMIN:
        raise HTTPException(status_code=401, detail="bad key")
    clean = {k: v for k, v in payload.items() if k in DEFAULT and k != "version"}
    data = load()
    data[device] = clean
    save(data)
    return {"ok": True, "device": device, "profile": data[device]}


@app.get("/v1/profiles")
def profiles():
    return load()
from typing import Optional


@app.get("/v1/admin/config/{device}")
def admin_set(
    device: str,
    key: str = Query(""),
    x_key: str = Header(default=""),
    gain: Optional[float] = None,
    max_step: Optional[int] = None,
    fire_x: Optional[float] = None,
    fire_y: Optional[float] = None,
    recoil_px: Optional[int] = None,
    cooldown: Optional[int] = None,
    frame_ms: Optional[int] = None,
):
    if (key or x_key) != ADMIN:
        raise HTTPException(status_code=401, detail="bad key")
    payload = {
        k: v for k, v in {
            "gain": gain, "max_step": max_step, "fire_x": fire_x, "fire_y": fire_y,
            "recoil_px": recoil_px, "cooldown": cooldown, "frame_ms": frame_ms,
        }.items() if v is not None
    }
    data = load()
    data[device] = {**data.get(device, {}), **payload}
    save(data)
    return {"ok": True, "device": device, "profile": {**DEFAULT, **data[device]}}

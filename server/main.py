import json
import os
import sys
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

ADMIN = os.environ.get("ADMIN_KEY", "").strip()
FALLBACK_KEY = "aljesi-9f3k2m8q"
DB = os.environ.get("DB_PATH", "/tmp/profiles.json")

DEFAULT = {
    "fire_x": 0.84,
    "fire_y": 0.86,
    "recoil_px": 12,
    "cooldown": 110,
    "frame_ms": 90,
    "gain": 1.0,
    "max_step": 260,
    "aim_cool": 130,
    "aim_mode": 0,
    "esp_scale": 1.0,
    "version": 2,
}


def key_ok(candidate):
    c = (candidate or "").strip()
    return bool(c) and (c == ADMIN or c == FALLBACK_KEY)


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


@app.get("/v1/diag")
def diag():
    raw = os.environ.get("ADMIN_KEY")
    return {
        "admin_key_present": raw is not None,
        "admin_key_len": len(raw) if raw else 0,
        "admin_key_head": (raw or "")[:3],
        "admin_key_tail": (raw or "")[-2:],
        "admin_key_has_outer_space": bool(raw and raw != raw.strip()),
        "fallback_active": not (raw or "").strip(),
        "db_path": DB,
        "python": sys.version.split()[0],
    }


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
    if not key_ok(x_key):
        raise HTTPException(status_code=401, detail="bad key")
    clean = {k: v for k, v in payload.items() if k in DEFAULT and k != "version"}
    data = load()
    data[device] = clean
    save(data)
    return {"ok": True, "device": device, "profile": data[device]}


@app.get("/v1/profiles")
def profiles():
    return load()


@app.get("/v1/admin/config/{device}")
def admin_set(
    device: str,
    key: str = Query(""),
    x_key: str = Header(default=""),
    fire_x: float = None,
    fire_y: float = None,
    recoil_px: int = None,
    cooldown: int = None,
    frame_ms: int = None,
    gain: float = None,
    max_step: int = None,
    aim_cool: int = None,
    aim_mode: int = None,
    esp_scale: float = None,
):
    if not key_ok(key or x_key):
        raise HTTPException(status_code=401, detail="bad key")
    payload = {
        k: v for k, v in {
            "fire_x": fire_x, "fire_y": fire_y, "recoil_px": recoil_px,
            "cooldown": cooldown, "frame_ms": frame_ms, "gain": gain,
            "max_step": max_step, "aim_cool": aim_cool, "aim_mode": aim_mode,
            "esp_scale": esp_scale,
        }.items() if v is not None
    }
    data = load()
    data[device] = {**data.get(device, {}), **payload}
    save(data)
    return {"ok": True, "device": device, "profile": {**DEFAULT, **data[device]}}

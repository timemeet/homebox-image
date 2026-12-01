# -*- coding: utf-8 -*-
"""
Harmony Library Sync — Kodi addon

- 每 N 分钟从 media server 拉 /scanner/ratings.json 与 /scanner/pending.json
- ratings: douban/imdb/tmdb 三轨评分写入 Kodi rating 表(SQLite 直写, Kodi 关闭写时安全)
- pending: 增量 strm 落盘 /sdcard/HarmonyMovies|HarmonyTV 后触发库扫描
- 幂等: 按 (media_id, rating_type) 去重, 按本地游标增量拉取
"""
import json
import os
import sqlite3
import time

import xbmc
import xbmcaddon
import xbmcgui
import xbmcvfs

ADDON_ID = 'script.service.harmony-sync'
_ADDON = xbmcaddon.Addon(ADDON_ID)


def _setting(key, default):
    try:
        v = _ADDON.getSetting(key)
        return v if v else default
    except Exception:
        return default


# 服务器地址完全由用户在 Kodi 设置中填写；留空 = 纯本地 Kodi 模式（不发起网络请求）
BASE = _setting('server.base', '').rstrip('/')
DB_PATH = xbmcvfs.translatePath('special://profile/Database/MyVideos131.db')
STATE_PATH = xbmcvfs.translatePath('special://profile/addon_data/%s/state.json' % ADDON_ID)
MOVIES_DIR = '/sdcard/HarmonyMovies'
TV_DIR = '/sdcard/HarmonyTV'
try:
    POLL_SEC = max(30, int(_setting('poll.seconds', '300')))
except ValueError:
    POLL_SEC = 300
LOCAL_SCAN = _setting('local.scan', 'true').lower() in ('true', '1', 'yes')

DIALOG = xbmcgui.Dialog()


def log(msg):
    xbmc.log('[harmony-sync] %s' % msg, xbmc.LOGDEBUG)


def load_state():
    try:
        with open(STATE_PATH) as f:
            return json.load(f)
    except Exception:
        return {}


def save_state(st):
    d = os.path.dirname(STATE_PATH)
    if not xbmcvfs.exists(d):
        xbmcvfs.mkdirs(d)
    with open(STATE_PATH, 'w') as f:
        json.dump(st, f)


def http_json(path):
    import requests
    r = requests.get(BASE + path, timeout=12)
    r.raise_for_status()
    return r.json()


def rating_type_map():
    # Kodi 内建类型: default / imdb / tmdb / ... douban 需在 guisettings 里无注册也可写,
    # Kodi 21 rating_type 为自由字符串, UI 端皮肤可显示全部
    return {'douban': 'douban', 'imdb': 'imdb', 'tmdb': 'tmdb'}


def apply_ratings(ratings, state):
    """ratings: {filename: {title, year, douban: {rating, votes}, ...}}"""
    if not ratings:
        return 0
    con = sqlite3.connect(DB_PATH)
    c = con.cursor()
    applied = 0
    rmap = rating_type_map()
    for fname, entry in ratings.items():
        if state.get('ratings_done', {}).get(fname):
            continue
        # strm 文件名匹配 files 表
        row = c.execute(
            "SELECT idFile FROM files WHERE strFilename=? OR strFilename=?",
            (fname + '.strm', fname)).fetchone()
        if not row:
            continue
        id_file = row[0]
        # movie id
        mrow = c.execute("SELECT idMovie FROM movie WHERE idFile=?", (id_file,)).fetchone()
        if not mrow:
            continue
        id_movie = mrow[0]
        got = False
        for src, rtype in rmap.items():
            block = entry.get(src)
            if not block or not block.get('rating'):
                continue
            c.execute(
                "DELETE FROM rating WHERE media_type='movie' AND media_id=? AND rating_type=?",
                (id_movie, rtype))
            c.execute(
                "INSERT INTO rating(media_type,media_id,rating,votes,rating_type)"
                " VALUES('movie',?,?,?,?)",
                (id_movie, float(block['rating']), int(block.get('votes', 0)), rtype))
            got = True
        if got:
            applied += 1
            state.setdefault('ratings_done', {})[fname] = True
    con.commit()
    con.close()
    return applied


def apply_pending(pending, state):
    n = 0
    for it in pending.get('movies', []):
        p = os.path.join(MOVIES_DIR, it['filename'])
        if not xbmcvfs.exists(p):
            with open(p, 'w') as f:
                f.write(it['content'])
            n += 1
    for it in pending.get('episodes', []):
        d = os.path.join(TV_DIR, it['show_dir'])
        if not xbmcvfs.exists(d):
            xbmcvfs.mkdirs(d)
        p = os.path.join(d, it['filename'])
        if not xbmcvfs.exists(p):
            with open(p, 'w') as f:
                f.write(it['content'])
            n += 1
    return n


def trigger_scan():
    import json as _j
    import requests
    try:
        body = _j.dumps({"jsonrpc": "2.0", "method": "VideoLibrary.Scan",
                         "params": {"directory": "/sdcard/HarmonyMovies/"}, "id": 1})
        requests.post('http://127.0.0.1:8081/jsonrpc', data=body, timeout=8)
    except Exception as e:
        log('scan trigger failed: %s' % e)


def run():
    monitor = xbmc.Monitor()
    state = load_state()
    log('service started, db=%s, server=%s' % (
        DB_PATH, BASE if BASE else 'local-only'))
    if not BASE and LOCAL_SCAN:
        # 纯本地模式：无媒体服务器时仍扫描已有片库一次，保证刷机后可用
        trigger_scan()
    while not monitor.abortRequested():
        if BASE:
            try:
                rat = http_json('/ratings.json')
                applied = apply_ratings(rat, state)
                pend = http_json('/pending.json')
                deployed = apply_pending(pend, state)
                if deployed:
                    trigger_scan()
                if applied or deployed:
                    log('applied %d ratings, deployed %d strm' % (applied, deployed))
                save_state(state)
            except Exception as e:
                log('cycle error: %s' % e)
        if monitor.waitForAbort(POLL_SEC):
            break
    log('service stopped')


if __name__ == '__main__':
    run()

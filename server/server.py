#!/usr/bin/env python3
"""BlackHuman: локальный сервер. Только стандартная библиотека Python."""
import argparse, hashlib, hmac, json, os, secrets, sqlite3, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

lock = threading.Condition()
db = None
seen = {}  # имя -> время последнего запроса, для статуса «в сети»


def init_db(path):
    global db
    db = sqlite3.connect(path, check_same_thread=False)
    db.executescript("""
        CREATE TABLE IF NOT EXISTS users(name TEXT PRIMARY KEY, salt BLOB, hash BLOB);
        CREATE TABLE IF NOT EXISTS tokens(token TEXT PRIMARY KEY, name TEXT);
        CREATE TABLE IF NOT EXISTS messages(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            sender TEXT, recipient TEXT, text TEXT, time INTEGER);
        CREATE TABLE IF NOT EXISTS profiles(name TEXT PRIMARY KEY, phone TEXT, bio TEXT, birthday TEXT);
    """)


def pw_hash(password, salt):
    return hashlib.pbkdf2_hmac("sha256", password.encode(), salt, 100_000)


class ApiError(Exception):
    def __init__(self, code, message):
        super().__init__(message)
        self.code = code


class Handler(BaseHTTPRequestHandler):
    timeout = 60

    def reply(self, code, data):
        body = json.dumps(data, ensure_ascii=False).encode()
        try:
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError):
            pass  # клиент уже закрыл соединение

    def body(self):
        try:
            size = int(self.headers.get("Content-Length", 0))
            if not 0 < size <= 32_000:
                raise ValueError
            data = json.loads(self.rfile.read(size))
            if not isinstance(data, dict):
                raise ValueError
            return data
        except ValueError:
            raise ApiError(400, "неверный запрос")

    def user(self):
        token = self.headers.get("Authorization", "").removeprefix("Bearer ")
        with lock:
            row = db.execute("SELECT name FROM tokens WHERE token=?", (token,)).fetchone()
        if not row:
            raise ApiError(401, "нужно войти заново")
        seen[row[0]] = time.monotonic()
        return row[0]

    def handle_api(self, method):
        url = urlparse(self.path)
        try:
            route = (method, url.path)
            if route in (("POST", "/register"), ("POST", "/login")):
                self.reply(200, self.auth(url.path == "/register", self.body()))
            elif route == ("GET", "/users"):
                me = self.user()
                with lock:
                    rows = db.execute("SELECT name FROM users WHERE name!=? ORDER BY name", (me,)).fetchall()
                names = [r[0] for r in rows]
                now = time.monotonic()
                online = [n for n in names if now - seen.get(n, -1000) < 40]
                self.reply(200, {"users": names, "online": online})
            elif route == ("GET", "/profile"):
                self.reply(200, self.profile(self.user()))
            elif route == ("POST", "/profile"):
                self.reply(200, self.save_profile(self.user(), self.body()))
            elif route == ("POST", "/send"):
                self.reply(200, self.send_message(self.user(), self.body()))
            elif route == ("GET", "/messages"):
                self.reply(200, self.messages(self.user(), parse_qs(url.query)))
            else:
                raise ApiError(404, "не найдено")
        except ApiError as e:
            self.reply(e.code, {"error": str(e)})

    def auth(self, register, data):
        name = str(data.get("name", "")).strip().lower()
        password = str(data.get("password", ""))
        if not (2 <= len(name) <= 24 and name.replace("_", "").isalnum()):
            raise ApiError(400, "имя: 2-24 буквы, цифры или _")
        if len(password) < 6:
            raise ApiError(400, "пароль: минимум 6 символов")
        with lock:
            row = db.execute("SELECT salt, hash FROM users WHERE name=?", (name,)).fetchone()
            if register:
                if row:
                    raise ApiError(409, "имя уже занято")
                salt = os.urandom(16)
                db.execute("INSERT INTO users VALUES(?,?,?)", (name, salt, pw_hash(password, salt)))
            elif not row or not hmac.compare_digest(row[1], pw_hash(password, row[0])):
                raise ApiError(403, "неверное имя или пароль")
            token = secrets.token_hex(32)
            db.execute("INSERT INTO tokens VALUES(?,?)", (token, name))
            db.commit()
        return {"name": name, "token": token}

    def profile(self, me):
        with lock:
            row = db.execute("SELECT phone,bio,birthday FROM profiles WHERE name=?", (me,)).fetchone()
        return dict(zip(("phone", "bio", "birthday"), row or ("", "", "")))

    def save_profile(self, me, data):
        limits = {"phone": 24, "bio": 300, "birthday": 24}
        values = [str(data.get(key, "")).strip()[:size] for key, size in limits.items()]
        with lock:
            db.execute("INSERT OR REPLACE INTO profiles VALUES(?,?,?,?)", (me, *values))
            db.commit()
        return self.profile(me)

    def send_message(self, me, data):
        to = str(data.get("to", ""))
        text = str(data.get("text", "")).strip()
        if not 0 < len(text) <= 4000:
            raise ApiError(400, "сообщение: 1-4000 символов")
        with lock:
            if not db.execute("SELECT 1 FROM users WHERE name=?", (to,)).fetchone():
                raise ApiError(404, "нет такого пользователя")
            cur = db.execute("INSERT INTO messages(sender,recipient,text,time) VALUES(?,?,?,?)",
                             (me, to, text, int(time.time())))
            db.commit()
            lock.notify_all()
        return {"id": cur.lastrowid}

    def messages(self, me, query):
        """Long polling: ждём новые сообщения до wait секунд."""
        try:
            after = int(query.get("after", ["0"])[0])
            wait = min(max(int(query.get("wait", ["0"])[0]), 0), 30)
        except ValueError:
            raise ApiError(400, "неверный запрос")
        sql = ("SELECT id,sender,recipient,text,time FROM messages "
               "WHERE id>? AND (sender=? OR recipient=?) ORDER BY id LIMIT 500")
        deadline = time.monotonic() + wait
        with lock:
            while True:
                rows = db.execute(sql, (after, me, me)).fetchall()
                left = deadline - time.monotonic()
                if rows or left <= 0:
                    break
                lock.wait(left)
        keys = ("id", "from", "to", "text", "time")
        return {"messages": [dict(zip(keys, r)) for r in rows]}

    def do_GET(self):
        self.handle_api("GET")

    def do_POST(self):
        self.handle_api("POST")


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default="0.0.0.0")
    ap.add_argument("--port", type=int, default=8080)
    ap.add_argument("--db", default=os.path.join(os.path.dirname(os.path.abspath(__file__)), "blackhuman.db"))
    args = ap.parse_args()
    init_db(args.db)
    print(f"BlackHuman сервер: http://{args.host}:{args.port}  (Ctrl+C — стоп)")
    try:
        ThreadingHTTPServer((args.host, args.port), Handler).serve_forever()
    except KeyboardInterrupt:
        pass

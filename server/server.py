#!/usr/bin/env python3
"""BlackHuman: локальный сервер. Только стандартная библиотека Python."""
import argparse, hashlib, hmac, json, os, secrets, sqlite3, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

lock = threading.Condition()
db = None
seen = {}  # имя -> время последнего запроса, для статуса «в сети»
auto_sent = {}  # (кто ответил, кому) -> когда, чтобы автоответ не повторялся постоянно
AUTO_PAUSE = 3600
failures = {}  # имя -> времена неудачных входов
MAX_FAILURES, FAIL_WINDOW = 10, 600

# поле профиля -> (максимальная длина, значение по умолчанию)
FIELDS = {
    "first": (32, ""), "last": (32, ""), "phone": (24, ""), "bio": (300, ""), "birthday": (24, ""),
    "see_phone": (6, "nobody"), "see_bio": (6, "all"), "see_birthday": (6, "all"),
    "channel": (48, ""), "auto_on": (1, ""), "auto_text": (300, ""),
}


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
        CREATE TABLE IF NOT EXISTS posts(
            id INTEGER PRIMARY KEY AUTOINCREMENT, owner TEXT, text TEXT, time INTEGER);
        CREATE TABLE IF NOT EXISTS renames(id INTEGER PRIMARY KEY AUTOINCREMENT, old TEXT, new TEXT);
    """)
    # база от прошлой версии: добавляем недостающие столбцы, данные сохраняются
    have = {row[1] for row in db.execute("PRAGMA table_info(profiles)")}
    for field in FIELDS:
        if field not in have:
            db.execute(f"ALTER TABLE profiles ADD COLUMN {field} TEXT")
    db.commit()
    seen.clear()
    auto_sent.clear()
    failures.clear()


def read_profile(name):
    """Вызывать под lock."""
    row = db.execute(f"SELECT {','.join(FIELDS)} FROM profiles WHERE name=?", (name,)).fetchone()
    return {key: (row[i] if row and row[i] is not None else FIELDS[key][1]) for i, key in enumerate(FIELDS)}


def display_name(name, first, last):
    return f"{first or ''} {last or ''}".strip() or name


def check_name(name):
    if not (2 <= len(name) <= 24 and name.replace("_", "").isalnum()):
        raise ApiError(400, "имя: 2-24 буквы, цифры или _")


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

    def user(self, touch=True):
        token = self.headers.get("Authorization", "").removeprefix("Bearer ")
        with lock:
            row = db.execute("SELECT name FROM tokens WHERE token=?", (token,)).fetchone()
        if not row:
            raise ApiError(401, "нужно войти заново")
        if touch:
            seen[row[0]] = time.monotonic()
        return row[0]

    def handle_api(self, method):
        url = urlparse(self.path)
        try:
            route = (method, url.path)
            if route in (("POST", "/register"), ("POST", "/login")):
                self.reply(200, self.auth(url.path == "/register", self.body()))
            elif route == ("GET", "/users"):
                self.reply(200, self.users(self.user()))
            elif route == ("GET", "/profile"):
                self.reply(200, self.profile(self.user()))
            elif route == ("POST", "/profile"):
                self.reply(200, self.save_profile(self.user(), self.body()))
            elif route == ("POST", "/send"):
                self.reply(200, self.send_message(self.user(), self.body()))
            elif route == ("GET", "/messages"):
                query = parse_qs(url.query)
                # peek: счётчик для другого аккаунта, он не должен выглядеть «в сети»
                self.reply(200, self.messages(self.user(touch="peek" not in query), query))
            elif route == ("POST", "/username"):
                self.reply(200, self.rename(self.user(), self.body()))
            elif route == ("GET", "/user"):
                self.user()
                self.reply(200, self.public_profile(parse_qs(url.query).get("name", [""])[0]))
            elif route == ("GET", "/channel"):
                self.user()
                self.reply(200, self.channel(parse_qs(url.query).get("owner", [""])[0]))
            elif route == ("POST", "/post"):
                self.reply(200, self.post(self.user(), self.body()))
            else:
                raise ApiError(404, "не найдено")
        except ApiError as e:
            self.reply(e.code, {"error": str(e)})

    def auth(self, register, data):
        name = str(data.get("name", "")).strip().lower()
        password = str(data.get("password", ""))
        check_name(name)
        if len(password) < 6:
            raise ApiError(400, "пароль: минимум 6 символов")
        with lock:
            row = db.execute("SELECT salt, hash FROM users WHERE name=?", (name,)).fetchone()
            if register and os.environ.get("REGISTRATION", "").strip().lower() == "closed":
                raise ApiError(403, "регистрация закрыта")
            now = time.monotonic()
            recent = [t for t in failures.get(name, []) if now - t < FAIL_WINDOW]
            if not register and len(recent) >= MAX_FAILURES:
                raise ApiError(429, "слишком много попыток, подожди 10 минут")
            if register:
                if row:
                    raise ApiError(409, "имя уже занято")
                salt = os.urandom(16)
                db.execute("INSERT INTO users VALUES(?,?,?)", (name, salt, pw_hash(password, salt)))
            elif not row or not hmac.compare_digest(row[1], pw_hash(password, row[0])):
                failures[name] = recent + [now]
                raise ApiError(403, "неверное имя или пароль")
            token = secrets.token_hex(32)
            db.execute("INSERT INTO tokens VALUES(?,?)", (token, name))
            db.commit()
        return {"name": name, "token": token}

    def users(self, me):
        with lock:
            rows = db.execute("SELECT u.name, p.first, p.last FROM users u LEFT JOIN profiles p "
                              "ON p.name=u.name WHERE u.name!=? ORDER BY u.name", (me,)).fetchall()
            renames = db.execute("SELECT id,old,new FROM renames ORDER BY id").fetchall()
        now = time.monotonic()
        return {"me": me,
                "users": [r[0] for r in rows],
                "names": {r[0]: display_name(*r) for r in rows},
                "online": [r[0] for r in rows if now - seen.get(r[0], -1000) < 40],
                "renames": [list(r) for r in renames]}

    def profile(self, me):
        with lock:
            return read_profile(me)

    def save_profile(self, me, data):
        """Меняются только присланные поля."""
        with lock:
            values = read_profile(me)
            for key, (size, default) in FIELDS.items():
                if key in data:
                    values[key] = str(data[key]).strip()[:size]
                    if key.startswith("see_") and values[key] not in ("all", "nobody"):
                        raise ApiError(400, "неверное значение видимости")
            marks = ",".join("?" * (len(FIELDS) + 1))
            db.execute(f"INSERT OR REPLACE INTO profiles(name,{','.join(FIELDS)}) VALUES({marks})",
                       (me, *values.values()))
            db.commit()
        return values

    def public_profile(self, name):
        with lock:
            if not db.execute("SELECT 1 FROM users WHERE name=?", (name,)).fetchone():
                raise ApiError(404, "нет такого пользователя")
            p = read_profile(name)
        result = {"name": name, "display": display_name(name, p["first"], p["last"]), "channel": p["channel"]}
        for key in ("phone", "bio", "birthday"):
            result[key] = p[key] if p["see_" + key] == "all" else ""
        return result

    def rename(self, me, data):
        new = str(data.get("name", "")).strip().lower()
        check_name(new)
        if new == me:
            return {"name": me}
        with lock:
            if db.execute("SELECT 1 FROM users WHERE name=?", (new,)).fetchone():
                raise ApiError(409, "имя уже занято")
            with db:  # всё или ничего
                for table, column in (("users", "name"), ("tokens", "name"), ("profiles", "name"),
                                      ("messages", "sender"), ("messages", "recipient"), ("posts", "owner")):
                    db.execute(f"UPDATE {table} SET {column}=? WHERE {column}=?", (new, me))
                db.execute("INSERT INTO renames(old,new) VALUES(?,?)", (me, new))
            seen[new] = seen.pop(me, time.monotonic())
        return {"name": new}

    def channel(self, owner):
        with lock:
            title = read_profile(owner)["channel"]
            rows = db.execute("SELECT id,text,time FROM posts WHERE owner=? ORDER BY id DESC LIMIT 100",
                              (owner,)).fetchall() if title else []
        return {"title": title, "posts": [dict(zip(("id", "text", "time"), r)) for r in rows]}

    def post(self, me, data):
        text = str(data.get("text", "")).strip()
        if not 0 < len(text) <= 2000:
            raise ApiError(400, "запись: 1-2000 символов")
        with lock:
            if not read_profile(me)["channel"]:
                raise ApiError(400, "сначала создай канал")
            cur = db.execute("INSERT INTO posts(owner,text,time) VALUES(?,?,?)", (me, text, int(time.time())))
            db.commit()
        return {"id": cur.lastrowid}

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
            self.auto_reply(to, me)
            db.commit()
            lock.notify_all()
        return {"id": cur.lastrowid}

    def auto_reply(self, owner, to):
        """Вызывать под lock. Ответ вставляется напрямую, поэтому два автоответчика не зациклятся."""
        p = read_profile(owner)
        now = time.monotonic()
        if owner == to or p["auto_on"] != "1" or not p["auto_text"]:
            return
        if now - auto_sent.get((owner, to), -AUTO_PAUSE) < AUTO_PAUSE:
            return
        auto_sent[(owner, to)] = now
        db.execute("INSERT INTO messages(sender,recipient,text,time) VALUES(?,?,?,?)",
                   (owner, to, "🤖 " + p["auto_text"], int(time.time())))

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
    ap.add_argument("--port", type=int, default=int(os.environ.get("PORT", 8080)))
    # на Railway база лежит на подключённом диске, иначе она стирается при каждом обновлении
    folder = os.environ.get("RAILWAY_VOLUME_MOUNT_PATH") or os.path.dirname(os.path.abspath(__file__))
    ap.add_argument("--db", default=os.path.join(folder, "blackhuman.db"))
    args = ap.parse_args()
    init_db(args.db)
    if os.environ.get("RAILWAY_ENVIRONMENT") and not os.environ.get("RAILWAY_VOLUME_MOUNT_PATH"):
        print("ВНИМАНИЕ: диск (Volume) не подключён, переписка пропадёт при перезапуске!")
    print(f"BlackHuman сервер: http://{args.host}:{args.port}  (Ctrl+C — стоп)")
    try:
        ThreadingHTTPServer((args.host, args.port), Handler).serve_forever()
    except KeyboardInterrupt:
        pass

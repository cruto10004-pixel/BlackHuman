import json, os, sqlite3, tempfile, threading, unittest, urllib.error, urllib.request
from http.server import ThreadingHTTPServer

import server


class Quiet(server.Handler):
    def log_message(self, *args):
        pass


class ServerTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        server.init_db(":memory:")
        cls.httpd = ThreadingHTTPServer(("127.0.0.1", 0), Quiet)
        threading.Thread(target=cls.httpd.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.httpd.shutdown()

    def call(self, path, data=None, token=""):
        req = urllib.request.Request(
            f"http://127.0.0.1:{self.httpd.server_port}{path}",
            json.dumps(data).encode() if data is not None else None,
            {"Authorization": f"Bearer {token}"})
        try:
            with urllib.request.urlopen(req, timeout=10) as r:
                return r.status, json.load(r)
        except urllib.error.HTTPError as e:
            return e.code, json.load(e)

    def test_account(self):
        cred = lambda n: {"name": n, "password": "secret1"}
        a = self.call("/register", cred("kate"))[1]["token"]
        b = self.call("/register", cred("ivan"))[1]["token"]
        self.call("/profile", {"first": "Катя", "phone": "123", "bio": "hi"}, a)
        self.call("/profile", {"last": "К"}, a)  # частичное сохранение не стирает остальное
        public = self.call("/user?name=kate", token=b)[1]
        self.assertEqual((public["display"], public["bio"], public["phone"]), ("Катя К", "hi", ""))
        self.assertEqual(self.call("/profile", {"see_bio": "x"}, a)[0], 400)

        self.assertEqual(self.call("/post", {"text": "раз"}, a)[0], 400)
        self.call("/profile", {"channel": "Мой", "auto_on": "1", "auto_text": "занята"}, a)
        self.assertEqual(self.call("/post", {"text": "раз"}, a)[0], 200)
        self.call("/send", {"to": "kate", "text": "1"}, b)
        self.call("/send", {"to": "kate", "text": "2"}, b)
        texts = [m["text"] for m in self.call("/messages?after=0", token=b)[1]["messages"]]
        self.assertEqual(texts, ["1", "🤖 занята", "2"])

        self.assertEqual(self.call("/username", {"name": "ivan"}, a)[0], 409)
        self.assertEqual(self.call("/username", {"name": "katya"}, a)[1]["name"], "katya")
        self.assertEqual(self.call("/users", token=a)[1]["me"], "katya")
        self.assertEqual(self.call("/channel?owner=katya", token=b)[1]["posts"][0]["text"], "раз")
        self.assertEqual(self.call("/messages?after=0", token=a)[1]["messages"][0]["to"], "katya")
        self.assertEqual(self.call("/login", cred("katya"))[0], 200)

    def test_protection(self):
        cred = {"name": "guard", "password": "secret1"}
        self.call("/register", cred)
        for _ in range(10):
            self.assertEqual(self.call("/login", {"name": "guard", "password": "wrong11"})[0], 403)
        self.assertEqual(self.call("/login", cred)[0], 429)
        os.environ["REGISTRATION"] = "closed"
        try:
            self.assertEqual(self.call("/register", {"name": "late", "password": "secret1"})[0], 403)
        finally:
            del os.environ["REGISTRATION"]

    def test_chat(self):
        cred = lambda n: {"name": n, "password": "secret1"}
        a = self.call("/register", cred("alice"))[1]["token"]
        b = self.call("/register", cred("боб"))[1]["token"]
        e = self.call("/register", cred("eve"))[1]["token"]
        self.assertEqual(self.call("/register", cred("alice"))[0], 409)
        self.assertEqual(self.call("/login", {"name": "alice", "password": "wrong11"})[0], 403)
        self.assertEqual(self.call("/users")[0], 401)
        users = self.call("/users", token=a)[1]
        self.assertIn("боб", users["users"])
        self.assertNotIn("eve", users["online"])

        self.assertEqual(self.call("/profile", {"bio": "обо мне"}, a)[1]["bio"], "обо мне")
        self.assertEqual(self.call("/profile", token=a)[1]["bio"], "обо мне")
        self.assertEqual(self.call("/profile", token=b)[1]["bio"], "")

        got = []
        t = threading.Thread(target=lambda: got.append(self.call("/messages?after=0&wait=5", token=b)))
        t.start()
        self.assertEqual(self.call("/send", {"to": "боб", "text": "привет"}, a)[0], 200)
        t.join()
        self.assertEqual(got[0][1]["messages"][0]["text"], "привет")
        self.assertEqual(self.call("/messages?after=0", token=e)[1]["messages"], [])


class MigrationTest(unittest.TestCase):
    def test_old_database_keeps_profile(self):
        path = os.path.join(tempfile.mkdtemp(), "old.db")
        old = sqlite3.connect(path)
        old.execute("CREATE TABLE profiles(name TEXT PRIMARY KEY, phone TEXT, bio TEXT, birthday TEXT)")
        old.execute("INSERT INTO profiles VALUES('a','1','био','')")
        old.commit()
        old.close()
        server.init_db(path)
        self.assertEqual(server.read_profile("a")["bio"], "био")
        self.assertEqual(server.read_profile("a")["see_phone"], "nobody")


if __name__ == "__main__":
    unittest.main()

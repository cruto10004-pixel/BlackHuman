import json, threading, unittest, urllib.error, urllib.request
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


if __name__ == "__main__":
    unittest.main()

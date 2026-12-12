import shlex
import unittest
from unittest.mock import patch

import server


class DiscoveryTest(unittest.IsolatedAsyncioTestCase):
    @patch("server.shell")
    @patch("server.discover")
    async def test_only_candidates(self, discover, shell):
        discover.return_value = {"hits": [{"url": "file:///x"}, {"url": "https://example.org/a"}]}
        result = await server.grab_discover(" maps ", "example.org", 2)
        self.assertEqual(result["candidates"], [{"url": "https://example.org/a"}])
        discover.assert_awaited_once_with({"query": "maps", "domain": "example.org", "limit": 2})
        shell.assert_not_called()
        with self.assertRaises(ValueError):
            await server.grab_discover("", limit=0)


class BridgeTest(unittest.TestCase):
    @patch("server.subprocess.run")
    def test_prepare_sends_one_literal_text_extra(self, run):
        run.return_value.returncode = 0
        run.return_value.stdout = "Status: ok"
        run.return_value.stderr = ""
        urls = ["https://x.com/u/status/1?x=1&y=2", "https://example.org/$value"]
        self.assertEqual(server.grab_prepare(urls)["status"], "sent_for_review")
        args = shlex.split(run.call_args.args[0][-1])
        self.assertEqual(args[args.index("android.intent.extra.TEXT") + 1], "\n".join(urls))
        self.assertIn(server.PACKAGE + "/.MainActivity", args)

    @patch("server.shell")
    def test_invalid_input_never_starts_an_activity(self, shell):
        for batch in ([], ["file:///tmp/x"], ["https://x.com/1\nhttps://x.com/2"]):
            with self.assertRaises(ValueError):
                server.grab_prepare(batch)
        shell.assert_not_called()

    @patch("server.shell")
    def test_queue_counts(self, shell):
        shell.return_value = "Row: 0 ready=3, failed=1, paused=true, active=false"
        self.assertEqual(server.grab_queue(), {"ready": 3, "failed": 1, "paused": True, "active": False})

    @patch("server.shell")
    def test_import_page(self, shell):
        shell.return_value = "Row: 0 source=https://x.com/1\nRow: 1 source=https://x.com/2"
        first = server.grab_sources(limit=1)
        self.assertEqual(first["next_offset"], 1)
        self.assertEqual(first["import_links"], {"format": "urls", "content": "https://x.com/1"})
        self.assertIsNone(server.grab_sources(offset=1)["next_offset"])
        self.assertIsNone(server.grab_sources(offset=2)["import_links"])

    @patch("server.shell")
    def test_unavailable_history_is_distinct_from_empty(self, shell):
        shell.return_value = "No result found."
        self.assertEqual(server.grab_sources()["total"], 0)
        shell.return_value = "Error while accessing provider"
        with self.assertRaises(RuntimeError):
            server.grab_sources()


if __name__ == "__main__":
    unittest.main()

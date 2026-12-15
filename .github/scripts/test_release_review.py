import datetime as dt
import importlib.util
import os
from pathlib import Path
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("release_review", Path(__file__).with_name("release_review.py"))
review = importlib.util.module_from_spec(spec)
spec.loader.exec_module(review)


class ReleaseReviewTest(unittest.TestCase):
    def test_window_and_chunk_limits(self):
        utc = dt.timezone.utc
        self.assertTrue(review.off_peak(dt.datetime(2026, 12, 15, 16, 0, tzinfo=utc)))
        self.assertTrue(review.off_peak(dt.datetime(2026, 12, 15, 21, 59, tzinfo=utc)))
        self.assertFalse(review.off_peak(dt.datetime(2026, 12, 15, 22, 0, tzinfo=utc)))
        self.assertFalse(review.off_peak(dt.datetime(2026, 12, 15, 15, 59, tzinfo=utc)))
        content = "中文\n" * 20000
        self.assertEqual(content, "".join(review.chunks(content)))
        with self.assertRaises(RuntimeError):
            review.chunks("x" * (review.CHUNK_SIZE * review.MAX_CHUNKS + 1))

    def test_duplicate_review_does_not_call_model(self):
        head, base = "a" * 40, "b" * 40
        pr = {"number": 4, "head": {"sha": head}, "draft": False,
              "labels": [{"name": review.LABEL}]}
        marker = f"<!-- onezip-deepseek-release-review:{base}:{head} -->"
        def pages(url, token):
            if "/pulls?" in url:
                return iter([pr])
            return iter([{"user": {"login": "github-actions[bot]"}, "body": marker}])
        def api(url, token, payload=None):
            self.assertTrue(url.endswith("/releases/latest"))
            return {"tag_name": "1.02"}
        with patch.dict(os.environ, {"GITHUB_REPOSITORY": "shed4329/onezip", "GITHUB_TOKEN": "test", "DEEPSEEK_API_KEY": "test"}), \
                patch.object(review, "off_peak", return_value=True), \
                patch.object(review, "paginated", side_effect=pages), \
                patch.object(review, "request", side_effect=api), \
                patch.object(review, "git", return_value=base), \
                patch.object(review, "review_chunk") as model:
            review.main()
            model.assert_not_called()

    def test_stale_pr_does_not_publish(self):
        head, base = "a" * 40, "b" * 40
        pr = {"number": 4, "head": {"sha": head}, "draft": False,
              "labels": [{"name": review.LABEL}]}
        def pages(url, token):
            return iter([pr] if "/pulls?" in url else [])
        def api(url, token, payload=None):
            if url.endswith("/releases/latest"):
                return {"tag_name": "1.02"}
            if url.endswith("/pulls/4"):
                return {"state": "open", "head": {"sha": "c" * 40}, "draft": False,
                        "labels": [{"name": review.LABEL}]}
            self.fail("A stale review must not be published")
        def git(*args):
            if args[0] == "fetch": return ""
            if args[0] == "rev-parse": return head if args[-1] == "FETCH_HEAD" else base
            return "diff --git a/a b/a\n+change\n"
        with patch.dict(os.environ, {"GITHUB_REPOSITORY": "shed4329/onezip", "GITHUB_TOKEN": "test", "DEEPSEEK_API_KEY": "test"}), \
                patch.object(review, "off_peak", return_value=True), \
                patch.object(review, "paginated", side_effect=pages), \
                patch.object(review, "request", side_effect=api), \
                patch.object(review, "git", side_effect=git), \
                patch.object(review.subprocess, "run"), \
                patch.object(review, "review_chunk", return_value="test finding"):
            with self.assertRaisesRegex(RuntimeError, "At least one"):
                review.main()

    def test_full_release_diff_is_reviewed_and_published(self):
        head, base = "a" * 40, "b" * 40
        pr = {"number": 4, "head": {"sha": head}, "draft": False,
              "labels": [{"name": review.LABEL}]}
        diff = "diff --git a/a b/a\n+change\n"
        published = []
        def pages(url, token):
            return iter([pr] if "/pulls?" in url else [])
        def api(url, token, payload=None):
            if url.endswith("/releases/latest"): return {"tag_name": "1.02"}
            if url.endswith("/pulls/4"): return {**pr, "state": "open"}
            if url.endswith("/issues/4/comments"):
                published.append(payload["body"])
                return {}
            self.fail(f"Unexpected endpoint: {url}")
        def git(*args):
            if args[0] == "fetch": return ""
            if args[0] == "rev-parse": return head if args[-1] == "FETCH_HEAD" else base
            self.assertIn(base, args)
            self.assertIn(head, args)
            return diff
        with patch.dict(os.environ, {"GITHUB_REPOSITORY": "shed4329/onezip", "GITHUB_TOKEN": "test", "DEEPSEEK_API_KEY": "test"}), \
                patch.object(review, "off_peak", return_value=True), \
                patch.object(review, "paginated", side_effect=pages), \
                patch.object(review, "request", side_effect=api), \
                patch.object(review, "git", side_effect=git), \
                patch.object(review.subprocess, "run") as ancestor, \
                patch.object(review, "review_chunk", return_value="test finding") as model:
            review.main()
            model.assert_called_once_with(diff, 1, 1, "test")
            ancestor.assert_called_once()
            self.assertEqual(1, len(published))
            self.assertIn(f"{base}:{head}", published[0])
            self.assertIn("test finding", published[0])


if __name__ == "__main__":
    unittest.main()

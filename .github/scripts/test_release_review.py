import datetime as dt
import hashlib
import importlib.util
import os
from pathlib import Path
from decimal import Decimal
import tempfile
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
        content = "diff --git a/a b/a\n--- a/a\n+++ b/a\n@@ -1 +1 @@\n" + "中文\n" * 100
        self.assertEqual(content, "".join(review.chunks(content)))
        with self.assertRaises(RuntimeError):
            review.chunks("diff --git a/a b/a\n@@ -1 +1 @@\n" + "x" * (review.CHUNK_SIZE + 1))

    def test_report_size_boundary_counts_utf8_bytes(self):
        review.check_report_size("a" * 65536)
        review.check_report_size("中" * 21845 + "a")
        with self.assertRaises(RuntimeError):
            review.check_report_size("中" * 21846)

    def test_file_groups_do_not_split_hunks(self):
        header = "diff --git a/a b/a\n--- a/a\n+++ b/a\n"
        hunk1 = "@@ -1 +1 @@\n" + "+a\n" * 8000
        hunk2 = "@@ -8001 +8001 @@\n" + "+b\n" * 8000
        parts = review.chunks(header + hunk1 + hunk2)
        self.assertEqual(2, len(parts))
        self.assertIn(hunk1, parts[0])
        self.assertIn(hunk2, parts[1])
        self.assertTrue(all(part.startswith(header) for part in parts))

    def test_same_commit_different_release_tags_have_different_checkpoints(self):
        self.assertNotEqual(review.review_marker("a" * 40, "1.02", "b" * 40),
                            review.review_marker("a" * 40, "1.03", "b" * 40))

    def test_checkpoint_marker_must_be_the_first_line_of_a_bot_comment(self):
        marker = review.review_marker("a" * 40, "1.02", "b" * 40)
        bot = {"login": "github-actions[bot]"}
        self.assertTrue(review.is_checkpoint({"user": bot, "body": marker + "\nreport"}, marker))
        self.assertFalse(review.is_checkpoint({"user": bot, "body": "report\n" + marker}, marker))
        self.assertFalse(review.is_checkpoint({"user": {"login": "someone"}, "body": marker}, marker))

    def test_git_output_preserves_embedded_carriage_returns(self):
        for raw in (b"+alpha\rbeta\n", b"+alpha\nbeta\n"):
            with self.subTest(raw=raw), patch.object(review.subprocess, "check_output", return_value=raw):
                self.assertEqual(raw.decode("utf-8"), review.git("diff"))

    def test_usage_accounting_and_budget_admission(self):
        Path("target").mkdir(exist_ok=True)
        with tempfile.TemporaryDirectory(dir="target") as temp:
            budget = review.Budget(str(Path(temp) / "usage.jsonl"), 4)
            usage = {"prompt_cache_hit_tokens": 1000, "prompt_cache_miss_tokens": 2000,
                     "prompt_tokens": 3000, "completion_tokens": 4000}
            budget.account({"usage": usage}, "part-1")
            self.assertEqual(Decimal("0.009262"), budget.spent)
            self.assertEqual({"hit": 1000, "miss": 2000, "output": 4000}, budget.totals)
            budget.spent = Decimal("4.999")
            with patch.object(review, "PRICE_CHECKED_UNTIL", dt.date.max):
                with self.assertRaisesRegex(RuntimeError, "US\\$5"):
                    budget.admit([{"role": "user", "content": "test"}], 8192, "part-2")
            with patch.object(review, "PRICE_CHECKED_UNTIL", dt.date.min):
                with self.assertRaisesRegex(RuntimeError, "price snapshot expired"):
                    budget.admit([{"role": "user", "content": "test"}], 8192, "part-2")
            with self.assertRaisesRegex(RuntimeError, "usage missing"):
                budget.account({}, "part-2")

    def test_real_review_path_accounts_for_each_response(self):
        Path("target").mkdir(exist_ok=True)
        with tempfile.TemporaryDirectory(dir="target") as temp:
            budget = review.Budget(str(Path(temp) / "usage.jsonl"), 4)
            response = {"choices": [{"finish_reason": "stop", "message": {"content": "A finding"}}],
                        "usage": {"prompt_cache_hit_tokens": 10, "prompt_cache_miss_tokens": 90,
                                  "prompt_tokens": 100, "completion_tokens": 20}}
            with patch.object(review, "off_peak", return_value=True), \
                    patch.object(review, "PRICE_CHECKED_UNTIL", dt.date.max), \
                    patch.object(review, "request", return_value=response) as api:
                self.assertEqual("A finding", review.review_chunk("diff", 1, 1, "fake", budget, lambda: None))
                self.assertEqual("A finding", review.review_chunk("diff", 2, 1, "fake", budget, lambda: None, ["A finding"]))
                self.assertEqual(2, api.call_count)
            self.assertEqual({"hit": 20, "miss": 180, "output": 40}, budget.totals)
            self.assertEqual(4, len(Path(budget.log_path).read_text(encoding="utf-8").splitlines()))

    def test_ineligible_pr_never_sends_a_paid_request(self):
        Path("target").mkdir(exist_ok=True)
        with tempfile.TemporaryDirectory(dir="target") as temp:
            budget = review.Budget(str(Path(temp) / "usage.jsonl"), 4)
            def deny():
                raise RuntimeError("label removed")
            with patch.object(review, "off_peak", return_value=True), \
                    patch.object(review, "request") as api:
                with self.assertRaisesRegex(RuntimeError, "label removed"):
                    review.review_chunk("diff", 1, 1, "fake", budget, deny)
                api.assert_not_called()
                self.assertEqual(Decimal("0"), budget.spent)

    def test_eligibility_requires_current_head_label_target_and_release(self):
        head = "a" * 40
        valid = {"state": "open", "head": {"sha": head}, "base": {"ref": "main"},
                 "draft": False, "labels": [{"name": review.LABEL}]}
        def check(pr, tag="1.02"):
            def api(url, token):
                return {"tag_name": tag} if url.endswith("/releases/latest") else pr
            with patch.object(review, "request", side_effect=api):
                with patch.object(review, "remote_tag_commit", return_value="b" * 40):
                    review.ensure_eligible("https://api.github.com/repos/a/b", "fake", 4, head, "1.02", "b" * 40)
        check(valid)
        for changed in ({"draft": True}, {"labels": []}, {"base": {"ref": "other"}},
                        {"head": {"sha": "b" * 40}}, {"state": "closed"}):
            with self.subTest(changed=changed), self.assertRaises(RuntimeError):
                check({**valid, **changed})
        with self.assertRaises(RuntimeError):
            check(valid, "1.03")
        with patch.object(review, "request", return_value={"tag_name": "1.02"}), \
                patch.object(review, "remote_tag_commit", return_value="c" * 40):
            with self.assertRaisesRegex(RuntimeError, "tag moved"):
                review.ensure_eligible("https://api.github.com/repos/a/b", "fake", 4, head, "1.02", "b" * 40)

    def test_expired_window_after_authorization_does_not_call_api(self):
        Path("target").mkdir(exist_ok=True)
        with tempfile.TemporaryDirectory(dir="target") as temp:
            budget = review.Budget(str(Path(temp) / "usage.jsonl"), 4)
            with patch.object(review, "off_peak", side_effect=[True, False]), patch.object(review, "request") as api:
                with self.assertRaisesRegex(RuntimeError, "off-peak"):
                    review.review_chunk("diff", 1, 1, "fake", budget, lambda: None)
                api.assert_not_called()

    def test_remote_annotated_tag_is_peeled_to_commit(self):
        with patch.object(review, "request", side_effect=[
            {"object": {"type": "tag", "sha": "a" * 40}},
            {"object": {"type": "commit", "sha": "b" * 40}},
        ]):
            self.assertEqual("b" * 40, review.remote_tag_commit("https://api.github.com/repos/a/b", "fake", "v1"))

    def test_duplicate_review_does_not_call_model(self):
        head, base = "a" * 40, "b" * 40
        pr = {"number": 4, "head": {"sha": head}, "draft": False,
              "labels": [{"name": review.LABEL}]}
        tag_hash = hashlib.sha256(b"1.02").hexdigest()
        marker = f"<!-- onezip-deepseek-release-review:{base}:{tag_hash}:{head} -->"
        def pages(url, token):
            if "/pulls?" in url:
                return iter([pr])
            return iter([{"user": {"login": "github-actions[bot]"}, "body": marker}])
        def api(url, token, payload=None, method=None):
            self.assertTrue(url.endswith("/releases/latest"))
            return {"tag_name": "1.02"}
        with patch.dict(os.environ, {"GITHUB_REPOSITORY": "shed4329/onezip", "GITHUB_TOKEN": "test", "DEEPSEEK_API_KEY": "test"}), \
                patch.object(review, "off_peak", return_value=True), \
                patch.object(review, "paginated", side_effect=pages), \
                patch.object(review, "request", side_effect=api), \
                patch.object(review, "remote_tag_commit", return_value=base), \
                patch.object(review, "git", return_value=base), \
                patch.object(review, "review_chunk") as model:
            review.main()
            model.assert_not_called()

    def test_stale_pr_does_not_publish(self):
        head, base = "a" * 40, "b" * 40
        pr = {"number": 4, "head": {"sha": head}, "base": {"ref": "main"}, "draft": False,
              "labels": [{"name": review.LABEL}]}
        def pages(url, token):
            return iter([pr] if "/pulls?" in url else [])
        def api(url, token, payload=None, method=None):
            if url.endswith("/releases/latest"):
                return {"tag_name": "1.02"}
            if url.endswith("/pulls/4"):
                return {"state": "open", "head": {"sha": "c" * 40}, "draft": False,
                        "labels": [{"name": review.LABEL}]}
            if url.endswith("/issues/4/comments") and method is None:
                return {"id": 10}
            if url.endswith("/issues/comments/10") and method == "PATCH":
                self.assertIn("未完成", payload["body"])
                return {}
            self.fail("A stale review must not be published")
        def git(*args):
            if args[0] == "fetch": return ""
            if args[0] == "rev-parse": return head if args[-1] == "FETCH_HEAD" else base
            return "diff --git a/a b/a\n+change\n"
        with patch.dict(os.environ, {"GITHUB_REPOSITORY": "shed4329/onezip", "GITHUB_TOKEN": "test", "DEEPSEEK_API_KEY": "test"}), \
                patch.object(review, "off_peak", return_value=True), \
                patch.object(review, "paginated", side_effect=pages), \
                patch.object(review, "request", side_effect=api), \
                patch.object(review, "remote_tag_commit", return_value=base), \
                patch.object(review, "git", side_effect=git), \
                patch.object(review.subprocess, "run"), \
                patch.object(review, "review_chunk", return_value="test finding"):
            with self.assertRaisesRegex(RuntimeError, "At least one"):
                review.main()

    def test_full_release_diff_is_reviewed_and_published(self):
        head, base = "a" * 40, "b" * 40
        pr = {"number": 4, "head": {"sha": head}, "base": {"ref": "main"}, "draft": False,
              "labels": [{"name": review.LABEL}]}
        diff = ("diff --git a/a b/a\n@@ -1 +1 @@\n" + "+a\n" * 8000
                + "diff --git a/b b/b\n@@ -1 +1 @@\n" + "+b\n" * 8000)
        published = []
        def pages(url, token):
            return iter([pr] if "/pulls?" in url else [])
        def api(url, token, payload=None, method=None):
            if url.endswith("/releases/latest"): return {"tag_name": "1.02"}
            if url.endswith("/pulls/4"): return {**pr, "state": "open"}
            if url.endswith("/issues/4/comments") and method is None:
                return {"id": 10}
            if url.endswith("/issues/comments/10") and method == "PATCH":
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
                patch.object(review, "remote_tag_commit", return_value=base), \
                patch.object(review, "review_chunk", return_value="test finding") as model:
            review.main()
            self.assertEqual(3, model.call_count)
            self.assertEqual(diff, model.call_args_list[-1].args[0])
            self.assertEqual(["test finding", "test finding"], model.call_args_list[-1].kwargs["findings"])
            ancestor.assert_called_once()
            self.assertEqual(1, len(published))
            self.assertIn(f"{base}:{hashlib.sha256(b'1.02').hexdigest()}:{head}", published[0])
            self.assertIn("test finding", published[0])

    def test_publish_timeout_does_not_overwrite_a_possibly_completed_report(self):
        head, base = "a" * 40, "b" * 40
        pr = {"number": 4, "state": "open", "head": {"sha": head},
              "base": {"ref": "main"}, "draft": False, "labels": [{"name": review.LABEL}]}
        updates = []
        def api(url, token, payload=None, method=None):
            if url.endswith("/releases/latest"): return {"tag_name": "1.02"}
            if url.endswith("/pulls/4"): return pr
            if url.endswith("/issues/4/comments"): return {"id": 10}
            if method == "PATCH":
                updates.append(payload["body"])
                raise TimeoutError("response lost")
            self.fail("Unexpected endpoint")
        def git(*args):
            if args[0] == "fetch": return ""
            if args[0] == "rev-parse": return head if args[-1] == "FETCH_HEAD" else base
            return "diff --git a/a b/a\n+change\n"
        with patch.dict(os.environ, {"GITHUB_REPOSITORY": "shed4329/onezip", "GITHUB_TOKEN": "test", "DEEPSEEK_API_KEY": "test"}), \
                patch.object(review, "off_peak", return_value=True), \
                patch.object(review, "paginated", side_effect=lambda url, token: iter([pr] if "/pulls?" in url else [])), \
                patch.object(review, "request", side_effect=api), \
                patch.object(review, "git", side_effect=git), \
                patch.object(review.subprocess, "run"), \
                patch.object(review, "remote_tag_commit", return_value=base), \
                patch.object(review, "review_chunk", return_value="finding"):
            with self.assertRaisesRegex(RuntimeError, "At least one"):
                review.main()
        self.assertEqual(1, len(updates))
        self.assertIn("DeepSeek 大版本審查", updates[0])


if __name__ == "__main__":
    unittest.main()

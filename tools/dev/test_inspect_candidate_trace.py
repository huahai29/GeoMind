from unittest import TestCase
from uuid import uuid4

from inspect_candidate_trace import summarize


def test_export(*sessions, evicted=0):
    events = []
    for source, steps in sessions:
        session = str(uuid4())
        events.extend(dict(id=session, source=source, step=step, count=count, wallMillis=0, elapsedMs=0,
                           resultType="do not echo", meaning="do not echo") for step, count in steps)
    return dict(schema=1, kind="trace", evicted=evicted, events=events)


class CandidateTraceTest(TestCase):
    def test_readies_do_not_mix_different_apps_or_echo_fields(self):
        src = test_export(
            ("QQ", [("START", 1), ("NO_SHORTCUT", 1)]),
            ("WECHAT", [("START", 1), ("NO_CHANNEL", 1)]),
            ("REFRESH_QQ", [("START", 1), ("ALREADY_FOLLOWED", 1), ("VISIBLE_BEFORE_SEARCH", 2), ("VISIBLE_AFTER_SEARCH", 0)]),
        )
        report = summarize(src, "qq")
        self.assertIn("1 次实时", report)
        self.assertIn("NO_SHORTCUT", report)
        self.assertIn("搜索前待选 2，搜索后 0", report)
        self.assertIn("清空搜索", report)
        self.assertNotIn("NO_CHANNEL", report)
        self.assertNotIn("do not echo", report)
        self.assertIn("没有该来源的刷新记录", summarize(src, "wechat"))

    def test_no_event_never_claims_that_os_did_not_post(self):
        data = test_export(("REFRESH_WECHAT", [("DISCONNECTED", 1)]), evicted=42)
        report = summarize(data, "wechat")
        self.assertIn("不能据此判定系统没投递", report)
        self.assertIn("可能被截断", report)
        self.assertIn("监听器未连接", report)

    def test_sample_export_and_extra_payload_fail_closed(self):
        with self.assertRaises(ValueError):
            summarize(dict(kind="reviewed_samples", schema=1, samples=["not a trace"]), "qq")
        data = test_export(("QQ", [("START", 1)]))
        data["events"][0]["body"] = "not allowed"
        with self.assertRaises(ValueError):
            summarize(data, "qq")

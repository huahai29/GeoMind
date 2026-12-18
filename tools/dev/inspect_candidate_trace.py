"""Summarize #06 from PR #67 metadata-only export. No networking or app changes."""
import argparse
import json
import sys
from collections import Counter
from pathlib import Path
from uuid import UUID

LIMIT = 1_000_000
SOURCES = {"qq": ("QQ", "REFRESH_QQ"), "wechat": ("WECHAT", "REFRESH_WECHAT")}
FIXED_FIELDS = {"schema", "kind", "build", "revision", "androidApi", "deviceModel", "evicted", "events"}
EVENT_FIELDS = {"id", "source", "step", "resultType", "meaning", "count", "wallMillis", "elapsedMs"}
CASES = {
    "NO_ACCESS": "刷新时未取得通知使用权",
    "MASTER_OFF": "刷新时监听总开关关闭",
    "DISCONNECTED": "刷新时监听器未连接",
    "REFRESH_READ_FAILED": "系统通知列表或排名读取失败",
    "NO_ACTIVE_MATCH": "刷新时没有仍留在通知栏的已选来源通知",
    "OLD_ANDROID": "系统版本不支持当前会话核验",
    "GROUP_SUMMARY": "系统通知为折叠汇总",
    "NO_RANK": "系统未提供通知排名",
    "NOT_CONVERSATION": "系统未标记为会话",
    "NO_SHORTCUT": "没有系统会话快捷方式",
    "NO_CHANNEL": "没有系统会话通道",
    "IDENTITY_MISMATCH": "系统会话身份校验未通过",
    "MISSING_TITLE": "未取得可信显示名称（刷新可能仍显示系统会话）",
    "DENIED_CONVERSATION": "尚未授权读取正文，属于预期保护",
}


def check(payload):
    if not isinstance(payload, dict) or payload.get("kind") != "trace" or payload.get("schema") != 1:
        raise ValueError("只接收 schema=1 的诊断步骤 JSON，不接收样本或原图")
    if set(payload) - FIXED_FIELDS:
        raise ValueError("检测到格式外字段，拒绝处理")
    events = payload.get("events")
    if not isinstance(events, list) or len(events) > 1000:
        raise ValueError("诊断步骤数量不符合导出格式")
    if type(payload.get("evicted")) is not int or payload["evicted"] < 0:
        raise ValueError("淘汰计数不符合导出格式")
    for item in events:
        if not isinstance(item, dict) or set(item) != EVENT_FIELDS:
            raise ValueError("诊断步骤不符合已知导出格式")
        if not all(isinstance(item[key], str) for key in ("id", "source", "step")):
            raise ValueError("步骤类型不符")
        if type(item["count"]) is not int or item["count"] < 0:
            raise ValueError("步骤计数不符")
        UUID(item["id"])
    return events


def summarize(payload, app):
    events = check(payload)
    posted, refresh = SOURCES[app]
    real = {}
    scans = {}
    for item in events:
        if item["source"] == posted:
            real.setdefault(item["id"], []).append(item)
        elif item["source"] == refresh:
            scans.setdefault(item["id"], []).append(item)
    report = [f"{'QQ / TIM' if app == 'qq' else '微信'}：记录到 {len(real)} 次实时通知链路、{len(scans)} 次刷新。"]
    if payload["evicted"] or any(rows[0]["step"] != "START" for rows in [*real.values(), *scans.values()]):
        report.append("记录可能被截断，缺失事件不能用来断定原因。")
    if not real:
        report.append("没有该来源的实时链路记录；不能据此判定系统没投递。确认开发记录开着、App 勾选且监听已连接。")
    if not scans:
        report.append("没有该来源的刷新记录。保留一条新通知，再到对话框点刷新。")
    realtime_flags = Counter(r["step"] for rows in real.values() for r in rows if r["step"] in CASES)
    for step, total in realtime_flags.items():
        report.append(f"实时 {step} ×{total}：{CASES[step]}。")
    for i, rows in enumerate(scans.values(), 1):
        counts = {row["step"]: row["count"] for row in rows}
        reasons = Counter(r["step"] for r in rows if r["step"] in CASES)
        report.append(f"刷新 {i}：")
        report.extend(f"  {step} ×{total}：{CASES[step]}。" for step, total in reasons.items())
        before, after = counts.get("VISIBLE_BEFORE_SEARCH"), counts.get("VISIBLE_AFTER_SEARCH")
        if before is not None:
            report.append(f"  已加入 {counts.get('ALREADY_FOLLOWED', 0)}，搜索前待选 {before}，搜索后 {after if after is not None else '未记录'}。")
        if before and after == 0:
            report.append("  有核验候选被当前搜索过滤，先清空搜索再截图对照。")
        if before is None and not reasons:
            report.append("  未记录结果；检查是否停止记录或记录已淘汰。")
    return "\n".join(report)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("trace", type=Path, help="只导出诊断步骤的 JSON")
    parser.add_argument("--app", required=True, choices=SOURCES)
    args = parser.parse_args()
    try:
        with args.trace.open("rb") as f:
            raw = f.read(LIMIT + 1)
        if len(raw) > LIMIT:
            raise ValueError("导出文件超出大小限制")
        print(summarize(json.loads(raw.decode("utf-8-sig")), args.app))
    except (OSError, ValueError):
        print("无法读取。请使用 #67 的「只导出诊断步骤」生成 JSON；不接受样本或截图。", file=sys.stderr)
        sys.exit(2)


if __name__ == "__main__":
    main()

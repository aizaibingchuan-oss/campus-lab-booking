"""通过真实 HTTP、MySQL、Redis 和 RocketMQ 验收。无需安装 Python 第三方包。"""

import argparse
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import json
import math
from pathlib import Path
import subprocess
from threading import Barrier
import time
from urllib.error import HTTPError
from urllib.request import Request, urlopen
from uuid import uuid4


ROOT = Path(__file__).resolve().parents[1]
PREFIX = uuid4().hex[:12]


def now_ms():
    return int(time.time() * 1000)


def require(assertion, message):
    if not assertion:
        raise AssertionError(message)


def wait_until(action, accepted, timeout=30, interval=0.12):
    deadline = time.monotonic() + timeout
    while True:
        latest = action()
        if accepted(latest):
            return latest
        if time.monotonic() >= deadline:
            raise AssertionError(f"等待超时，最后一次结果为 {latest!r}")
        time.sleep(interval)


def p95(values):
    ordered = sorted(values)
    return round(ordered[math.ceil(len(ordered) * 0.95) - 1], 2)


class Lab:
    def __init__(self, base):
        self.base = base.rstrip("/")
        password = json.loads((ROOT / ".runtime/app.env.json").read_text(encoding="utf-8-sig"))["LAB_PRACTICE_ADMIN_PASSWORD"]
        self.admin = self.login("lab-practice-admin", password)

    def call(self, path, method="GET", token=None, data=None, key=None, expected=(200,)):
        headers = {"Accept": "application/json"}
        payload = None
        if token:
            headers["Authorization"] = f"Bearer {token}"
        if key:
            headers["Idempotency-Key"] = str(key)
        if data is not None:
            headers["Content-Type"] = "application/json"
            payload = json.dumps(data).encode()
        request = Request(f"{self.base}{path}", data=payload, headers=headers, method=method)
        try:
            with urlopen(request, timeout=15) as response:
                status, raw = response.status, response.read()
        except HTTPError as error:
            status, raw = error.code, error.read()
        body = json.loads(raw) if raw else None
        require(status in expected, f"{method} {path} 预期 {expected}，实际 {status} {body}")
        return status, body

    def login(self, username, password):
        return self.call("/api/auth/login", "POST", data={"username": username, "password": password})[1]["token"]

    def student(self, number):
        username = f"lab-{PREFIX}-{number}"
        password = uuid4().hex[:24]
        self.call("/api/auth/register", "POST", data={"username": username, "password": password}, expected=(201,))
        return self.login(username, password)

    def device(self, label):
        return self.call("/api/admin/devices", "POST", self.admin, {
            "code": f"{PREFIX}-{label}",
            "name": f"实验设备 {label}",
            "location": "实验室 A",
        }, expected=(201,))[1]

    def slot(self, label, mode, capacity=1, grace=60000, warm=True):
        device = self.device(label)
        now = now_ms()
        opens = now + 1800 if mode == "HOT" else now
        slot = self.call("/api/admin/slots", "POST", self.admin, {
            "deviceId": device["id"], "mode": mode, "opensAt": opens,
            "startsAt": now + 2000, "endsAt": now + 180000,
            "capacity": capacity, "checkInGraceMs": grace,
        }, expected=(201,))[1]
        if mode == "HOT" and warm:
            self.call(f"/api/admin/slots/{slot['id']}/warm", "POST", self.admin, expected=(204,))
            self.call(f"/api/admin/slots/{slot['id']}/warm", "POST", self.admin, expected=(204,))
            require(self.stats(slot)["redisRemaining"] == capacity, "重复预热改变了 Redis 余量")
        return slot

    def open(self, slot):
        time.sleep(max(0, (slot["opensAt"] - now_ms() + 35) / 1000))

    def submit(self, slot, token, key=None, expected=(200, 202, 409)):
        return self.call(f"/api/slots/{slot['id']}/bookings", "POST", token, key=key or uuid4(), expected=expected)

    def result(self, slot, token, request, expected=(200,)):
        return self.call(f"/api/slots/{slot['id']}/requests/{request}", token=token, expected=expected)[1]

    def terminal(self, slot, token, request, target="CONFIRMED"):
        return wait_until(lambda: self.result(slot, token, request),
                          lambda body: body["status"] == target)

    def arm(self, slot, fault):
        self.call(f"/api/admin/experiments/slots/{slot['id']}/faults/{fault}", "POST", self.admin, expected=(204,))

    def stats(self, slot):
        return self.call(f"/api/admin/experiments/slots/{slot['id']}", token=self.admin)[1]

    def counters(self, section):
        return self.call(f"/api/admin/experiments/{section}", token=self.admin)[1]

    def cancel(self, token, booking_id, expected=(200,)):
        return self.call(f"/api/bookings/{booking_id}/cancel", "POST", token, expected=expected)[1]


def cache_experiment(lab):
    device = lab.device("cache")
    url = f"/api/devices/{device['id']}"
    baseline = lab.counters("cache")
    require(lab.call(url)[1]["location"] == "实验室 A", "设备首读位置异常")
    require(lab.call(url)[1]["location"] == "实验室 A", "设备命中结果异常")
    missing = 2_000_000_000 + int(PREFIX[:7], 16)
    for _ in range(2):
        lab.call(f"/api/devices/{missing}", expected=(404,))
    lab.call(f"/api/admin/devices/{device['id']}", "PUT", lab.admin, {
        "name": device["name"], "location": "实验室 B",
    }, expected=(204,))
    require(lab.call(url)[1]["location"] == "实验室 B", "设备修改后缓存未失效")
    end = lab.counters("cache")
    delta = {key: end[key] - baseline[key] for key in baseline}
    require(delta == {"databaseReads": 3, "hits": 1, "emptyHits": 1, "redisErrors": 0},
            f"设备缓存命中或回源次数错误 {delta}")
    return delta


def load_experiment(lab, mode, tokens, capacity):
    slot = lab.slot(f"load-{mode.lower()}", mode, capacity)
    lab.open(slot)
    gate = Barrier(len(tokens))

    def reserve(token):
        gate.wait(timeout=15)
        began = time.perf_counter()
        code, body = lab.submit(slot, token)
        submitted = (time.perf_counter() - began) * 1000
        if code == 202:
            lab.terminal(slot, token, body["requestId"])
        confirmed = (time.perf_counter() - began) * 1000 if code != 409 else None
        return code, submitted, confirmed, body.get("reason")

    with ThreadPoolExecutor(max_workers=len(tokens)) as pool:
        results = list(pool.map(reserve, tokens))
    codes = Counter(result[0] for result in results)
    successful_http = 202 if mode == "HOT" else 200
    require(codes == {successful_http: capacity, 409: len(tokens) - capacity}, f"{mode} 响应计数错误 {codes}")
    require(all(item[3] == "SOLD_OUT" for item in results if item[0] == 409), "拒绝原因应全为名额已满")
    stat = lab.stats(slot)
    require(stat["activeBookings"] == stat["bookingRows"] == capacity, f"{mode} 预约落库数量错误 {stat}")
    require(stat["mysqlRemaining"] == 0, f"{mode} MySQL 余量错误 {stat}")
    if mode == "HOT":
        require(stat["redisRemaining"] == 0, f"Redis 余量错误 {stat}")
    require(stat["requestRows"] == (capacity if mode == "HOT" else len(tokens)), f"{mode} 账本数量错误 {stat}")
    return {"slot": slot["id"], "httpCodes": dict(codes), "dbRequestRows": stat["requestRows"],
            "confirmed": stat["bookingRows"], "mysqlRemaining": stat["mysqlRemaining"],
            "redisRemaining": stat["redisRemaining"],
            "submitP95Ms": p95([item[1] for item in results]),
            "confirmedP95Ms": p95([item[2] for item in results if item[2] is not None])}


def broker_experiment(lab, tokens):
    slot = lab.slot("broker", "HOT")
    counters = lab.counters("mq")
    for fault in ("TRANSACTION_UNKNOWN", "CONSUMER_RETRY", "OUTBOX_FAIL"):
        lab.arm(slot, fault)
    lab.open(slot)
    key = uuid4()
    _, body = lab.submit(slot, tokens[0], key, expected=(202,))
    require(lab.submit(slot, tokens[0], key, expected=(202, 200))[1]["requestId"] == body["requestId"],
            "幂等重试改变了请求 ID")
    # 使用新幂等键重复抢相同时段应被用户索引拦下。
    _, duplicate = lab.submit(slot, tokens[0], expected=(409,))
    require(duplicate["reason"] == "ALREADY_BOOKED", f"一人一单检验错误 {duplicate}")
    receipt = lab.terminal(slot, tokens[0], body["requestId"])
    latest = wait_until(lambda: lab.counters("mq"),
                        lambda c: c["committedChecks"] > counters["committedChecks"]
                        and c["commandRedeliveries"] > counters["commandRedeliveries"])
    wait_until(lambda: lab.call("/api/notifications", token=tokens[0])[1],
               lambda notices: any(n["requestId"] == body["requestId"] and n["status"] == "CONFIRMED"
                                   for n in notices))
    stat = lab.stats(slot)
    require(stat["bookingRows"] == 1 and stat["publishRetries"] >= 1, f"确认幂等或 Outbox 重试未发生 {stat}")
    lab.result(slot, tokens[1], body["requestId"], expected=(404,))
    lab.cancel(tokens[1], receipt["bookingId"], expected=(404,))
    lab.arm(slot, "REPUBLISH_RELEASE")
    for _ in range(2):
        cancelled = lab.cancel(tokens[0], receipt["bookingId"])
        require(cancelled["status"] == "CANCELLED", "重复取消返回不一致")
    released = wait_until(lambda: lab.stats(slot), lambda c: c["redisRemaining"] == 1 and c["unpublishedEvents"] == 0)
    duplicate_result = wait_until(lambda: lab.counters("mq"),
                                  lambda c: c["repeatedReleases"] > counters["repeatedReleases"])
    require(released["mysqlRemaining"] == 1 and released["activeBookings"] == 0, "取消后数据库余量错误")
    return {"slot": slot["id"], "committedChecks": latest["committedChecks"] - counters["committedChecks"],
            "commandRedeliveries": latest["commandRedeliveries"] - counters["commandRedeliveries"],
            "repeatedReleaseEvents": duplicate_result["repeatedReleases"] - counters["repeatedReleases"],
            "publishRetries": released["publishRetries"], "mysqlRemainingAfterCancel": released["mysqlRemaining"],
            "redisRemainingAfterCancel": released["redisRemaining"], "bookingRows": released["bookingRows"],
            "crossUserAccess": "404"}


def boundary_experiment(lab, tokens):
    cold = lab.slot("bound-normal", "NORMAL")
    key = uuid4()
    with ThreadPoolExecutor(max_workers=2) as pool:
        attempts = list(pool.map(lambda _: lab.submit(cold, tokens[0], key, expected=(200,))[1], range(2)))
    require(attempts[0] == attempts[1], "同一个普通预约幂等键返回了不同记录")
    _, sold_out = lab.submit(cold, tokens[1], expected=(409,))
    require(sold_out["reason"] == "SOLD_OUT", "普通时段超约")
    with ThreadPoolExecutor(max_workers=2) as pool:
        list(pool.map(lambda _: lab.cancel(tokens[0], attempts[0]["bookingId"]), range(2)))
    released = lab.stats(cold)
    require(released["mysqlRemaining"] == 1 and released["activeBookings"] == 0, "重复取消名额异常")
    lab.submit(cold, tokens[1], expected=(200,))
    replaced = lab.stats(cold)
    require(replaced["mysqlRemaining"] == 0 and replaced["activeBookings"] == 1, "取消后无法重新预约")

    hot = lab.slot("bound-hot", "HOT", warm=False)
    lab.open(hot)
    _, response = lab.submit(hot, tokens[1], expected=(503,))
    require(response["error"] == "HOT_SLOT_NOT_WARM" and lab.stats(hot)["requestRows"] == 0,
            "未预热的热门入口不应写 MySQL 账本")
    return {"normalDuplicateRequests": 2, "normalBookingRowsBeforeRebook": released["bookingRows"],
            "normalRemainingAfterTwoCancels": released["mysqlRemaining"],
            "confirmedAfterRebook": replaced["activeBookings"],
            "hotWithoutWarmHttp": 503, "hotWithoutWarmRequestRows": 0}


def pending_experiment(lab, token):
    slot = lab.slot("pending", "HOT")
    lab.arm(slot, "ABANDON_PREHOLD")
    lab.open(slot)
    _, body = lab.submit(slot, token, expected=(202,))
    receipt = lab.terminal(slot, token, body["requestId"], "FAILED")
    stat = wait_until(lambda: lab.stats(slot), lambda c: c["redisRemaining"] == 1 and c["unpublishedEvents"] == 0)
    require(receipt["reason"] == "PENDING_TIMEOUT" and stat["bookingRows"] == 0 and stat["mysqlRemaining"] == 1,
            "孤立预占没有正确补偿")
    return {"slot": slot["id"], "status": receipt["status"], "reason": receipt["reason"],
            "mysqlRemaining": stat["mysqlRemaining"], "redisRemaining": stat["redisRemaining"]}


def attendance_experiment(lab, tokens):
    slot = lab.slot("attendance", "HOT", grace=2600)
    lab.open(slot)
    _, body = lab.submit(slot, tokens[0], expected=(202,))
    lab.terminal(slot, tokens[0], body["requestId"])
    lab.terminal(slot, tokens[0], body["requestId"], "NO_SHOW")
    released = wait_until(lambda: lab.stats(slot), lambda c: c["redisRemaining"] == 1)
    require(released["mysqlRemaining"] == 1, "未签到没有恢复 MySQL 余量")
    _, refill = lab.submit(slot, tokens[1], expected=(202,))
    replacement = lab.terminal(slot, tokens[1], refill["requestId"])
    _, checked_in = lab.call(f"/api/bookings/{replacement['bookingId']}/check-in", "POST", tokens[1])
    require(checked_in["status"] == "CHECKED_IN", "重新预约后无法签到")
    stat = lab.stats(slot)
    require(stat["mysqlRemaining"] == stat["redisRemaining"] == 0 and stat["activeBookings"] == 1,
            f"签到与重新分配余量错误 {stat}")
    return {"slot": slot["id"], "expiredStatus": "NO_SHOW", "replacementStatus": "CHECKED_IN",
            "mysqlRemaining": stat["mysqlRemaining"], "redisRemaining": stat["redisRemaining"]}


def outage_experiment(lab, token):
    """仅停止实验 Redis 的 16380 实例。启动脚本复用同一份 AOF。"""
    hot = lab.slot("outage-hot", "HOT")
    cold = lab.slot("outage-normal", "NORMAL")
    lab.open(hot)
    details = f"/api/devices/{hot['deviceId']}"
    lab.call(details)
    baseline = lab.counters("cache")
    redis_cli = ["wsl", "-d", "Ubuntu-22.04", "--cd", "/tmp", "--", "redis-cli", "-p", "16380"]
    config = subprocess.check_output(redis_cli + ["--raw", "CONFIG", "GET", "dir"])
    require(b"/var/tmp/lab-device-booking-practice-redis" in config, "16380 上不是本项目 Redis 实例")
    try:
        subprocess.run(redis_cli + ["SHUTDOWN"], check=True, timeout=15)
        require(lab.call(details)[1]["id"] == hot["deviceId"], "Redis 断开后设备查询不能回源")
        _, error = lab.submit(hot, token, expected=(503,))
        require(error["error"] == "HOT_STOCK_UNAVAILABLE", f"热点未快速失败 {error}")
        require(lab.submit(cold, token, expected=(200,))[1]["status"] == "CONFIRMED", "普通预约受 Redis 影响")
        after = lab.counters("cache")
        require(after["databaseReads"] == baseline["databaseReads"] + 1 and after["redisErrors"] > baseline["redisErrors"],
                "未观察到 Redis 故障回源")
    finally:
        subprocess.run(["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File",
                        str(ROOT / "scripts/Start-Local.ps1"), "-RedisOnly"], check=True, timeout=45)
    require(lab.stats(hot)["requestRows"] == 0, "Redis 失败时热门请求访问了 MySQL 账本")
    _, receipt = lab.submit(hot, token, expected=(202,))
    lab.terminal(hot, token, receipt["requestId"])
    return {"hotOfflineHttp": 503, "normalOfflineHttp": 200,
            "detailFallbackDatabaseReads": after["databaseReads"] - baseline["databaseReads"],
            "hotAfterRestart": "CONFIRMED"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", default="http://127.0.0.1:18082")
    parser.add_argument("--requests", type=int, default=100)
    parser.add_argument("--capacity", type=int, default=20)
    parser.add_argument("--redis-restart", action="store_true")
    parser.add_argument("--output", type=Path, default=ROOT / "reports/local-experiment.json")
    args = parser.parse_args()
    require(0 < args.capacity < args.requests <= 300, "要求 0 < capacity < requests <= 300")
    lab = Lab(args.base)
    with ThreadPoolExecutor(max_workers=12) as pool:
        tokens = list(pool.map(lab.student, range(args.requests)))
    report = {"runAt": datetime.now(timezone.utc).astimezone().isoformat(),
              "requests": args.requests, "capacity": args.capacity, "scenarios": {}}

    def run(label, action):
        print(f"Running {label}", flush=True)
        report["scenarios"][label] = action()
        print(json.dumps(report["scenarios"][label], ensure_ascii=False), flush=True)

    run("cache", lambda: cache_experiment(lab))
    run("normal", lambda: load_experiment(lab, "NORMAL", tokens, args.capacity))
    run("hot", lambda: load_experiment(lab, "HOT", tokens, args.capacity))
    run("rocketmq", lambda: broker_experiment(lab, tokens))
    run("boundaries", lambda: boundary_experiment(lab, tokens))
    run("pendingCompensation", lambda: pending_experiment(lab, tokens[0]))
    run("attendance", lambda: attendance_experiment(lab, tokens))
    if args.redis_restart:
        run("redisOutage", lambda: outage_experiment(lab, tokens[0]))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"Saved {args.output}", flush=True)


if __name__ == "__main__":
    main()

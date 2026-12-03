"""Run a flash sale against the local demo Compose project. Python 3.9+."""

import argparse
import datetime as dt
import json
import subprocess
import time
from pathlib import Path
from urllib.request import Request, urlopen


ROOT = Path(__file__).resolve().parents[1]


def compose(*args, stdin=None):
    return subprocess.run(
        ["docker", "compose", *args], cwd=ROOT, input=stdin, text=True,
        encoding="utf-8", stdout=subprocess.PIPE, check=True,
    ).stdout.strip()


def redis(database, *args):
    return compose("exec", "-T", "redis", "sh", "-c",
                   'REDISCLI_AUTH="$REDIS_PASSWORD" exec redis-cli --raw "$@"',
                   "redis-cli", "-n", database, *args)


def api(base, path, method="GET", body=None, token=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    data = json.dumps(body).encode() if body is not None else None
    with urlopen(Request(base + "/api" + path, data, headers, method=method), timeout=15) as response:
        return json.load(response)


def value(result):
    if result.get("success") is not True:
        raise RuntimeError(result.get("errorMsg", "Unexpected application response"))
    return result.get("data")


def login(base, database, phone):
    cooldown_ms = int(redis(database, "PTTL", "login:code:cooldown:" + phone))
    if cooldown_ms >= 0:
        print("Waiting for the local demo login cooldown.", flush=True)
        time.sleep(cooldown_ms / 1000 + 0.25)
    value(api(base, "/user/code?phone=" + phone, "POST"))
    code = redis(database, "GET", "login:code:" + phone)
    return value(api(base, "/user/login", "POST", {"phone": phone, "code": code}))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--prepare-only", action="store_true", help="create a voucher for a browser walkthrough")
    args = parser.parse_args()
    binding = compose("port", "web", "80")
    if not binding.startswith("127.0.0.1:") or compose("exec", "-T", "app", "printenv", "LOGIN_CODE_MODE") != "local":
        raise RuntimeError("Set WEB_BIND_ADDRESS=127.0.0.1 and LOGIN_CODE_MODE=local, then recreate app and web.")
    base = "http://" + binding
    database = compose("exec", "-T", "app", "printenv", "REDIS_DATABASE")
    admin = login(base, database, "13800000001")
    now = dt.datetime.fromisoformat(compose("exec", "-T", "app", "date", "+%Y-%m-%dT%H:%M:%S"))
    coupon = {"shopId": 1, "title": "CitySeek Demo " + now.strftime("%H%M%S"),
              "payValue": 500, "actualValue": 1000, "stock": 2,
              "beginTime": (now - dt.timedelta(minutes=1)).isoformat(),
              "endTime": (now + dt.timedelta(hours=1)).isoformat()}
    voucher = int(value(api(base, "/voucher/seckill", "POST", coupon, admin)))
    print(f'{coupon["title"]}, voucher {voucher}: {base}/shop-detail.html?id=1', flush=True)
    if args.prepare_only:
        return

    buyer = login(base, database, "13800138000")
    submit = f"/voucher-order/seckill/{voucher}"
    order = value(api(base, submit, "POST", token=buyer))
    if not isinstance(order, str) or not order.isdecimal():
        raise RuntimeError("Expected an accepted order with a string ID")
    print(f"Accepted order {order}", flush=True)
    deadline = time.monotonic() + 45
    while True:
        status = value(api(base, "/voucher-order/status/" + order, token=buyer))
        if status["status"] == "SUCCESS":
            break
        if status["status"] != "PENDING" or time.monotonic() >= deadline:
            raise RuntimeError(f"Order {order}: {status}")
        time.sleep(0.25)
    recovered = value(api(base, f"/voucher-order/mine/voucher/{voucher}", token=buyer))
    duplicate = api(base, submit, "POST", token=buyer)
    if recovered != order:
        raise RuntimeError(f"Recovered order {recovered!r} differs from accepted order {order}")
    if duplicate.get("success") is not False or "重复" not in duplicate.get("errorMsg", ""):
        raise RuntimeError(f"Expected duplicate rejection for this two-ticket demo: {duplicate}")
    counts = compose("exec", "-T", "mysql", "sh", "-c",
                     'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -N -B -u"$MYSQL_USER" cityseek',
                     stdin=f"SELECT COUNT(*) FROM tb_voucher_order WHERE voucher_id={voucher};\n"
                           f"SELECT stock FROM tb_seckill_voucher WHERE voucher_id={voucher};\n")
    redis_stock = redis(database, "GET", f"seckill:stock:{voucher}")
    if counts.splitlines() != ["1", "1"] or redis_stock != "1":
        raise RuntimeError(f"Unexpected MySQL order count/stock {counts!r}, Redis stock {redis_stock}")
    print("PASS: SUCCESS, duplicate rejected, order recovered, MySQL orders=1, MySQL/Redis stock=1/1")


if __name__ == "__main__":
    main()

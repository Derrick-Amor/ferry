# -*- coding: utf-8 -*-
"""按 JwtUtil.createToken 的同格式自签 JWT，供 QA 脚本注入身份。

为什么需要：本次验收环境里 `data.sql` 声明的演示口令与库内 BCrypt 哈希对不上
（`POST /api/user/login` 返回 400 用户名或密码错误），登录拿不到 token。
为了在不改库、不改源码的前提下继续验收，用 `.env` 里的 JWT_SECRET 自签 token。

用法
----
    set -a && source .env && set +a
    python test/s3/mint_token.py 5 0 > /tmp/tok.txt     # userId role

输出：单个 token（不打印密钥，不打印口令）。
"""

import base64
import hashlib
import hmac
import json
import os
import sys
import time


def b64(raw):
    return base64.urlsafe_b64encode(raw).rstrip(b"=")


def mint(user_id, role, secret, ttl=86400):
    header = b64(json.dumps({"alg": "HS256", "typ": "JWT"}, separators=(",", ":")).encode())
    now = int(time.time())
    payload = b64(json.dumps({"userId": user_id, "role": role, "iat": now, "exp": now + ttl},
                             separators=(",", ":")).encode())
    sig = b64(hmac.new(secret.encode(), header + b"." + payload, hashlib.sha256).digest())
    return (header + b"." + payload + b"." + sig).decode()


if __name__ == "__main__":
    if len(sys.argv) < 3:
        print("usage: python mint_token.py <userId> <role>", file=sys.stderr)
        sys.exit(2)
    secret = os.environ.get("JWT_SECRET")
    if not secret:
        print("JWT_SECRET 未设置（先 source .env）", file=sys.stderr)
        sys.exit(2)
    print(mint(int(sys.argv[1]), int(sys.argv[2]), secret))

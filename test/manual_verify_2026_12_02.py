"""手动验收脚本：只验证本轮改动的接口，跑完把数据恢复原状。

用法：python test/manual_verify_2026_12_02.py
依赖：容器已启动，前端 8088 可访问（用来验证头像静态资源）。
"""
import base64
import json
import urllib.error
import urllib.request
import uuid

BASE = "http://localhost:8088"
API = BASE + "/api"

COURSE_ID = 1


def call(path, method="GET", data=None, token=None):
    headers = {}
    body = None
    if data is not None:
        body = json.dumps(data).encode()
        headers["Content-Type"] = "application/json"
    if token:
        headers["Authorization"] = "Bearer " + token
    req = urllib.request.Request(API + path, data=body, headers=headers, method=method)
    with urllib.request.urlopen(req, timeout=60) as resp:
        return json.loads(resp.read())


def login(username, password):
    r = call("/user/login", "POST", {"username": username, "password": password})
    assert r["code"] == 200, r
    return r["data"]["token"], r["data"]["user"]


def multipart(field, filename, content, ctype):
    boundary = "----ferry" + uuid.uuid4().hex
    body = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="{field}"; filename="{filename}"\r\n'
        f"Content-Type: {ctype}\r\n\r\n"
    ).encode() + content + f"\r\n--{boundary}--\r\n".encode()
    return body, f"multipart/form-data; boundary={boundary}"


def main():
    token, user = login("student01", "123456")
    print("1. 登录成功:", user["username"], "role=", user["role"])

    origin = call("/user/info", token=token)["data"]
    print("   原始资料:", {k: origin.get(k) for k in ("nickname", "realName", "phone", "email", "avatar")})

    course_before = call(f"/course/{COURSE_ID}", token=token)["data"].get("collected")
    jobs = call("/job/list?page=1&size=1", token=token)["data"]["list"]
    job_id = jobs[0]["id"]
    job_before = call(f"/job/{job_id}", token=token)["data"].get("collected")

    try:
        # ---------- 课程收藏 ----------
        print("2. 课程详情 collected =", course_before)
        if course_before:
            call(f"/course/collect/{COURSE_ID}", "POST", token=token)
        assert call(f"/course/{COURSE_ID}", token=token)["data"]["collected"] is False
        call(f"/course/collect/{COURSE_ID}", "POST", token=token)
        after = call(f"/course/{COURSE_ID}", token=token)["data"]["collected"]
        mine = call("/course/my/collections", token=token)["data"]
        print("3. 收藏后 collected =", after, "| 课程收藏列表:", [c["courseName"] for c in mine])
        assert after is True
        assert any(c["id"] == COURSE_ID for c in mine)

        # ---------- 岗位收藏 ----------
        if job_before:
            call(f"/job/collect/{job_id}", "POST", token=token)
        call(f"/job/collect/{job_id}", "POST", token=token)
        job_after = call(f"/job/{job_id}", token=token)["data"].get("collected")
        job_mine = call("/job/my/collections", token=token)["data"]
        print("4. 岗位", job_id, "collected:", job_before, "->", job_after,
              "| 收藏总数:", len(job_mine))
        assert job_after is True

        # ---------- 个人资料 ----------
        call("/user/info", "PUT", {
            "nickname": origin["nickname"],
            "realName": origin["realName"],
            "phone": origin["phone"],
            "email": origin["email"],
        }, token=token)
        info = call("/user/info", token=token)["data"]
        print("5. 资料保存后:", info["nickname"], info["phone"], info["email"])
        assert info["phone"] == origin["phone"]
        assert info["email"] == origin["email"]

        # 重复手机号应被拒（admin 的号码）。注意项目约定是 HTTP 200 + body.code，
        # 不能用 HTTPError 来判断「有没有被拒」。
        dup = call("/user/info", "PUT", {"phone": "13800000001"}, token=token)
        print("6. 重复手机号响应:", dup["code"], dup["message"])
        assert dup["code"] == 400
        unchanged = call("/user/info", token=token)["data"]["phone"]
        assert unchanged == origin["phone"], "被拒的修改不应该落库"

        # ---------- 头像上传 ----------
        png = base64.b64decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAgAAAAIAQMAAAD+wSzIAAAABlBMVEX///+/v7+vzD0D"
            "AAAAFElEQVR4nGP4z8DwHwyBNAMDAwAyYgX9n4kAAAAASUVORK5CYII="
        )
        body, ctype = multipart("file", "avatar.png", png, "image/png")
        req = urllib.request.Request(API + "/user/avatar", data=body, method="POST",
                                     headers={"Authorization": "Bearer " + token,
                                              "Content-Type": ctype})
        with urllib.request.urlopen(req, timeout=60) as resp:
            up = json.loads(resp.read())
        url = up["data"]["url"]
        print("7. 头像上传:", up["code"], url)
        with urllib.request.urlopen(BASE + url, timeout=30) as resp:
            print("   静态访问:", resp.status, resp.headers.get("Content-Type"), len(resp.read()), "bytes")
        assert call("/user/info", token=token)["data"]["avatar"] == url

        # 清除头像：必须真的写回 null，而不是被 updateById 忽略
        call("/user/info", "PUT", {"avatar": ""}, token=token)
        cleared = call("/user/info", token=token)["data"].get("avatar")
        print("8. 清除头像后:", cleared)
        assert cleared is None, "清空头像必须真的写回 null"
    finally:
        # 无论断言是否失败，都把演示数据恢复成脚本运行前的样子
        call("/user/info", "PUT", {
            "nickname": origin["nickname"],
            "realName": origin["realName"],
            "phone": origin["phone"],
            "email": origin["email"],
            "avatar": origin.get("avatar") or "",
        }, token=token)
        restored = call("/user/info", token=token)["data"]
        print("9. 已恢复资料:", {k: restored.get(k) for k in ("nickname", "phone", "email", "avatar")})

        for path, cid, want in (("/course", COURSE_ID, course_before), ("/job", job_id, job_before)):
            now = call(f"{path}/{cid}", token=token)["data"].get("collected")
            if now != want:
                call(f"{path}/collect/{cid}", "POST", token=token)
            final_state = call(f"{path}/{cid}", token=token)["data"].get("collected")
            print("   已恢复", path, cid, "收藏状态:", final_state)


if __name__ == "__main__":
    main()

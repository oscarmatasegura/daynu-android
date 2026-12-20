"""Run the social smoke test on the disposable local Daynu stack with Python 3."""

import base64
from concurrent.futures import ThreadPoolExecutor
import json
import re
import subprocess
import sys
import time
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import Request, urlopen
from uuid import UUID, uuid4

API = "http://127.0.0.1:54321"
MAIL = "http://127.0.0.1:54324"
EDGE = "/functions/v1/daynu-social?"
BUCKET = "/storage/v1/object/authenticated/daynu-social/"
JPEG = base64.b64decode(
    "/9j/4AAQSkZJRgABAQEAYABgAAD/2wBDAAMCAgMCAgMDAwMEAwMEBQgFBQQEBQoHBwYIDAoMDAsKCwsNDhIQDQ4RDgsLEBYQERMUFRUVDA8XGBYUGBIUFRT/2wBDAQMEBAUEBQkFBQkUDQsNFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBT/wAARCAAEAAQDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwD8sr+/l1GdZZVhRlijhAggSFdqIqKSqAAsQoLMRuZssxLMSSiikkoqy2Dc/9k="
)


def psql(statement):
    return subprocess.check_output(
        ["docker", "exec", "supabase_db_daynu", "psql", "-XAtq", "-v", "ON_ERROR_STOP=1", "-U", "postgres", "-c", statement],
        text=True,
    ).strip()


def request(url, key=None, token=None, payload=None, method=None, expected=200):
    headers = {"apikey": key} if key else {}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    if isinstance(payload, dict):
        headers["Content-Type"] = "application/json"
        payload = json.dumps(payload).encode()
    elif payload is not None:
        headers["Content-Type"] = "image/jpeg"
    try:
        with urlopen(Request(url, data=payload, headers=headers, method=method), timeout=35) as result:
            status, data, content_type = result.status, result.read(), result.headers.get("Content-Type", "")
    except HTTPError as error:
        status, data, content_type = error.code, error.read(), error.headers.get("Content-Type", "")
    if status not in ((expected,) if isinstance(expected, int) else expected):
        raise AssertionError(f"{url.split('?')[0]}: HTTP {status}, expected {expected}")
    return json.loads(data) if data and "application/json" in content_type else data


def run(open_registration=False):
    cli = ["npx", "--yes", "supabase@3.4.0", "status", "-o", "json"]
    if sys.platform == "win32":
        cli = ["cmd.exe", "/d", "/c", *cli]
    config = json.loads(subprocess.check_output(cli, text=True, stderr=subprocess.DEVNULL))
    assert config["API_URL"] == API, "Expected the local Daynu API"
    anon = config["ANON_KEY"]
    admin = config["SERVICE_ROLE_KEY"]

    def api(path, token=None, payload=None, expected=200, method=None):
        return request(API + path, anon, token, payload, method, expected)

    def rpc(name, user, **args):
        return api("/rest/v1/rpc/daynu_" + name, user["access_token"], args)

    def edge(action, user=None, post=None, body=None, expected=200):
        params = {"action": action}
        if post:
            params["post"] = post
        return api(EDGE + urlencode(params), user and user["access_token"], body, expected)

    users = []
    direct_post = str(uuid4())
    addresses = [f"daynu-{uuid4().hex}@example.com" for _ in range(2)]
    enabled = psql("select enabled::text from social_private.settings")
    invited_only = psql("select invited_only::text from social_private.settings")
    assert enabled in ("true", "false") and invited_only in ("true", "false")
    post = str(uuid4())
    blocked_post = str(uuid4())

    def sign_in(email):
        api("/auth/v1/otp", payload={"email": email, "create_user": True})
        for _ in range(20):
            mailbox = request(MAIL + "/api/v1/search?" + urlencode({"query": "to:" + email}))
            messages = mailbox.get("messages") or []
            if messages:
                message = request(MAIL + "/api/v1/message/" + messages[0]["ID"])
                match = re.search(r"<strong>([0-9]{6})</strong>", message.get("HTML", ""))
                assert match, "Expected a six-digit code in the local template"
                session = api("/auth/v1/verify", payload={"email": email, "token": match[1], "type": "email"})
                users.append(session)
                return session
            time.sleep(0.5)
        raise AssertionError("OTP did not arrive in the local inbox")

    try:
        edge("download", post=post, expected=401)
        a, b = (sign_in(address) for address in addresses)
        a_id, b_id = (str(UUID(user["user"]["id"])) for user in users)
        if open_registration:
            psql("update social_private.settings set enabled=true, invited_only=false")
        else:
            psql("update social_private.settings set enabled=true, invited_only=true; "
                 f"insert into social_private.members values ('{a_id}'), ('{b_id}')")

        st = rpc("social_status", a)
        assert {"enabled", "eligible", "has_profile", "invited_only"}.issubset(st.keys())
        assert st["invited_only"] is not open_registration and st["eligible"] is True

        for user, user_id, avatar_val in ((a, a_id, "av_a"), (b, b_id, "av_b")):
            assert rpc("save_profile", user, p_alias="qa_" + user_id[:8], p_display_name="Daynu Test",
                       p_avatar=avatar_val, p_visibility="private", p_discoverable=True) == user_id

        # Private profile lookup must not leak avatar before friendship
        found = rpc("find_alias", a, p_alias="qa_" + b_id[:8])
        assert found["status"] == "found" and found.get("avatar") is None

        # Pilot invited_only blocks 'daynu' audience even if profile is public
        assert rpc("save_profile", a, p_alias="qa_" + a_id[:8], p_display_name="Daynu Test",
                   p_avatar="av_a", p_visibility="public", p_discoverable=False) == a_id
        assert rpc("prepare_post", a, p_id=blocked_post, p_body="Should be blocked", p_goal_kind="daily",
                   p_audience="daynu", p_photo=False) == "audience_changed"
        assert rpc("save_profile", a, p_alias="qa_" + a_id[:8], p_display_name="Daynu Test",
                   p_avatar="av_a", p_visibility="private", p_discoverable=False) == a_id

        api("/rest/v1/rpc/daynu_activity_inbox", payload={}, expected=401)
        code = rpc("create_invitation", a)
        assert rpc("redeem_invitation", b, p_code=code) == "pending"
        assert rpc("redeem_invitation", b, p_code=code) == "unavailable"
        request_activity = rpc("activity_inbox", a)
        assert request_activity["unread"] == 1
        assert request_activity["items"][0]["kind"] == "friend_request"
        assert request_activity["items"][0]["avatar"] is None
        assert rpc("activity_inbox", b)["items"] == []
        # Pending request must not leak private avatar
        assert rpc("list_friends", b)[0].get("avatar") is None
        assert rpc("list_friends", a)[0].get("avatar") is None

        assert rpc("prepare_post", a, p_id=post, p_body="A synthetic completed goal", p_goal_kind="monthly",
                   p_audience="friends", p_photo=True) == "draft"
        edge("upload", b, post, JPEG, expected=404)
        edge("upload", a, post, b"not an image", expected=422)
        metadata = b"Exif\0\0daynu-private-test-tag"
        tagged = JPEG[:2] + b"\xff\xe1" + (len(metadata) + 2).to_bytes(2, "big") + metadata + JPEG[2:]
        assert edge("upload", a, post, tagged) == {"ready": True}
        assert edge("upload", a, post, tagged) == {"ready": True}
        assert rpc("publish_post", a, p_id=post) == "published"
        assert rpc("publish_post", a, p_id=post) == "published"
        edge("download", b, post, expected=404)
        assert rpc("change_friend", a, p_user=b_id, p_action="accept") is True
        # Accepted friendship exposes avatar and alpha.1 fields
        friends_a = rpc("list_friends", a)
        assert friends_a[0]["avatar"] == "av_b" and {"user_id", "alias", "display_name", "status", "incoming"}.issubset(friends_a[0].keys())

        feed_b = rpc("list_posts", b, p_author=None)
        assert len(feed_b) == 1
        assert {"id", "author_id", "alias", "display_name", "body", "goal_kind", "audience", "published_at", "has_photo"}.issubset(feed_b[0].keys())

        # Concurrency test: 6 simultaneous idempotent set_cheer(true) calls consume only 1 quota attempt
        with ThreadPoolExecutor(max_workers=6) as pool:
            results = list(pool.map(lambda _: rpc("set_cheer", b, p_post=post, p_enabled=True), range(6)))
        assert results == ["cheered"] * 6
        inbox = rpc("activity_inbox", a)
        assert inbox["unread"] == 1 and len(inbox["items"]) == 1
        event = inbox["items"][0]["id"]
        assert rpc("activity_post", a, p_event=event)["id"] == post
        assert rpc("activity_post", b, p_event=event) is None
        api("/rest/v1/rpc/daynu_mark_activity", b["access_token"], {"p_event": event}, expected=(200, 204))
        assert rpc("activity_inbox", a, p_summary=True)["unread"] == 1
        attempts = psql(f"select attempts from social_private.rate_limits where user_id='{b_id}' and action='cheer'")
        assert attempts == "1", f"Expected 1 quota attempt for concurrent idempotent cheers, got {attempts}"
        assert len(rpc("list_posts", a, p_author=a_id)[0]["cheers"]) == 1
        assert rpc("list_posts", b, p_author=None)[0]["cheers"] == []
        assert metadata not in edge("download", b, post)
        assert metadata not in api(EDGE + urlencode({"action": "download", "post": post, "variant": "photo"}), b["access_token"])
        api(BUCKET + post + "/photo.jpg", b["access_token"], expected=(400, 403, 404))

        assert rpc("prepare_direct_post", a, p_id=direct_post, p_peer=b_id, p_body="Private milestone",
                   p_goal_kind="weekly", p_photo=True) == "draft"
        assert edge("upload", a, direct_post, tagged) == {"ready": True}
        edge("download", b, direct_post, expected=404)
        assert rpc("send_direct_post", a, p_id=direct_post) == "sent"
        assert rpc("chat_post", b, p_message=direct_post)["body"] == "Private milestone"
        assert metadata not in edge("download", b, direct_post)
        assert all(item["id"] != direct_post for item in rpc("list_posts", b, p_author=None))
        assert rpc("withdraw_message", a, p_id=direct_post) is True
        assert rpc("chat_post", b, p_message=direct_post) is None
        edge("download", b, direct_post, expected=404)

        # Race test: concurrent cheer vs unfriend must leave 0 cheers and revoke photo access
        with ThreadPoolExecutor(max_workers=2) as pool:
            f_cheer = pool.submit(rpc, "set_cheer", b, p_post=post, p_enabled=True)
            f_unfriend = pool.submit(rpc, "change_friend", a, p_user=b_id, p_action="remove")
            assert f_cheer.result() in ("cheered", "unavailable")
            assert f_unfriend.result() is True
        assert psql(f"select count(*) from social_private.cheers where post_id='{post}' and user_id='{b_id}'") == "0"
        edge("download", b, post, expected=404)
        assert rpc("list_posts", b, p_author=None) == []
        assert rpc("list_posts", a, p_author=a_id)[0]["cheers"] == []
        assert rpc("activity_inbox", a)["items"] == []
        assert rpc("activity_post", a, p_event=event) is None

        # Re-friend: old cheers must NOT reappear
        code2 = rpc("create_invitation", a)
        assert rpc("redeem_invitation", b, p_code=code2) == "pending"
        assert rpc("change_friend", a, p_user=b_id, p_action="accept") is True
        assert rpc("list_posts", a, p_author=a_id)[0]["cheers"] == []
        assert rpc("list_posts", b, p_author=None)[0]["cheered_by_me"] is False
        assert metadata not in edge("download", b, post)

        # Race test: concurrent cheer vs block must leave 0 cheers and hide blocked avatar
        with ThreadPoolExecutor(max_workers=2) as pool:
            f_cheer2 = pool.submit(rpc, "set_cheer", b, p_post=post, p_enabled=True)
            f_block = pool.submit(rpc, "set_block", a, p_user=b_id, p_blocked=True)
            assert f_cheer2.result() in ("cheered", "unavailable")
            assert f_block.result() is True
        assert psql(f"select count(*) from social_private.cheers where post_id='{post}' and user_id='{b_id}'") == "0"
        blocks_a = rpc("list_blocks", a)
        assert len(blocks_a) == 1 and "avatar" not in blocks_a[0]
        edge("download", b, post, expected=404)
        assert rpc("list_posts", b, p_author=None) == []

        edge("delete-account", b, body={}, expected=202)
        assert psql(f"select count(*) from auth.users where id='{b_id}'") == "0"
        edge("delete-account", a, body={}, expected=202)
        edge("download", a, post, expected=(401, 404))
        print("PASS: OTP, privacy, direct goal sharing, idempotent cheers, unfriend/block races, JPEG metadata, activity and deletion")
    finally:
        request(API + "/storage/v1/object/daynu-social", admin, admin,
                {"prefixes": [f"{item}/{file}" for item in (post, direct_post) for file in ("photo.jpg", "thumb.jpg")]},
                "DELETE", (200, 404))
        psql(f"delete from social_private.cleanup_jobs where target_id in ('{post}', '{direct_post}') or owner_id in "
             "(select id from auth.users where email in ('" + "','".join(addresses) + "')); "
             "delete from auth.users where email in ('" + "','".join(addresses) + "'); "
             "update social_private.settings set enabled=" + enabled + ", invited_only=" + invited_only)


if __name__ == "__main__":
    run(open_registration="--open-registration" in sys.argv[1:])

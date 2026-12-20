"""Two-session shared-goal smoke test against the loopback Supabase stack."""

from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
import json
import subprocess
import sys
from uuid import UUID, uuid4

from social_smoke import API, psql, request


def run():
    cli = ["npx", "--yes", "supabase@3.4.0", "status", "-o", "json"]
    if sys.platform == "win32":
        cli = ["cmd.exe", "/d", "/c", *cli]
    config = json.loads(subprocess.check_output(cli, text=True, stderr=subprocess.DEVNULL))
    assert config["API_URL"] == API
    anon = config["ANON_KEY"]
    admin = config["SERVICE_ROLE_KEY"]
    users = []

    def account():
        email, password = f"goal-{uuid4().hex}@example.invalid", uuid4().hex
        created = request(API + "/auth/v1/admin/users", admin, admin, {
            "email": email, "password": password, "email_confirm": True,
        }, expected=(200, 201))
        uid = str(UUID(created["id"]))
        users.append(uid)
        session = request(API + "/auth/v1/token?grant_type=password", anon, payload={
            "email": email, "password": password,
        })
        return uid, session["access_token"]

    def rpc(name, token, **args):
        return request(API + "/rest/v1/rpc/daynu_" + name, anon, token, args)

    enabled, invited = psql("select enabled::text, invited_only::text from social_private.settings").split("|")
    assert {enabled, invited} <= {"true", "false"}
    try:
        psql("update social_private.settings set enabled = true, invited_only = false")
        alice, a = account()
        bob, b = account()
        carol, c = account()
        for uid, token in [(alice, a), (bob, b), (carol, c)]:
            assert rpc("save_profile", token, p_alias="goal_" + UUID(uid).hex[:16],
                       p_display_name="Daynu Test", p_avatar=None, p_visibility="private", p_discoverable=True) == uid
        request(API + "/rest/v1/rpc/daynu_chat_goal", anon, payload={"p_peer": bob}, expected=(401, 403))
        assert rpc("chat_goal", a, p_peer=bob) is None
        for peer in [bob, carol]:
            low, high = sorted([alice, peer])
            psql("insert into social_private.friendships (user_low,user_high,requested_by,status,accepted_at) "
                 f"values ('{low}','{high}','{alice}','accepted',now())")

        goal = str(uuid4())
        stage = rpc("chat_goal", a, p_peer=bob)["stage"]
        draft = dict(p_peer=bob, p_id=goal, p_title="Walk on Saturday", p_description="", p_stage=stage)
        yesterday = (datetime.now(timezone.utc).date() - timedelta(days=1)).isoformat()
        past_date = dict(p_target_date=yesterday, p_target_zone="UTC")
        assert rpc("propose_chat_goal", a, **draft, **past_date) == "past_date"
        assert rpc("propose_chat_goal", a, **draft) == "sent"
        assert rpc("propose_chat_goal", a, **draft) == "sent"
        assert rpc("chat_goal", c, p_peer=alice, p_id=goal) is None
        messages = rpc("list_messages", b, p_peer=alice)["items"]
        assert [(m["kind"], m["body"]) for m in messages] == [("goal_card", "…")]
        assert rpc("chat_goal", b, p_peer=alice, p_id=goal)["title"] == draft["p_title"]

        def change(token, peer, version, action, **fields):
            return rpc("change_chat_goal", token, p_peer=peer, p_id=goal, p_version=version, p_action=action, **fields)

        assert change(b, alice, 1, "counteroffer", p_title="Yesterday", **past_date) == "past_date"
        assert change(b, alice, 1, "counteroffer", p_title="Walk on Sunday") == "updated"
        assert change(a, bob, 1, "accept") == "stale"
        assert change(a, bob, 2, "accept") == "updated"
        with ThreadPoolExecutor(max_workers=2) as pool:
            results = [
                pool.submit(change, a, bob, 3, "complete"),
                pool.submit(change, b, alice, 3, "complete"),
            ]
            a_result, b_result = [result.result() for result in results]
        assert sorted([a_result, b_result]) == ["stale", "updated"]
        assert (change(a, bob, 4, "complete") if a_result == "stale"
                else change(b, alice, 4, "complete")) == "updated"
        assert rpc("chat_goal", b, p_peer=alice, p_id=goal)["status"] == "completed"
        assert rpc("change_friend", b, p_user=alice, p_action="remove") is True
        assert rpc("chat_goal", a, p_peer=bob, p_id=goal) is None
        print("Local HTTP: shared goal, past dates, private card, version conflict and revocation verified.")
    finally:
        try:
            for uid in users:
                request(API + "/auth/v1/admin/users/" + uid, admin, admin, method="DELETE", expected=(200, 204))
        finally:
            psql(f"update social_private.settings set enabled = {enabled}, invited_only = {invited}")


if __name__ == "__main__":
    run()

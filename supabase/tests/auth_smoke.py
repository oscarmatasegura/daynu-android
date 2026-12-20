"""Exercise password auth against the local Daynu stack and Mailpit."""
import json
import re
import subprocess
import sys
import time
from urllib.parse import urlencode
from uuid import uuid4

from social_smoke import API, MAIL, psql, request


def run(closed=False):
    cli = ["npx", "--yes", "supabase@3.4.0", "status", "-o", "json"]
    if sys.platform == "win32":
        cli = ["cmd.exe", "/d", "/c", *cli]
    config = json.loads(subprocess.check_output(cli, text=True, stderr=subprocess.DEVNULL))
    assert config["API_URL"] == API
    anon = config["ANON_KEY"]

    def api(path, body, token=None, method="POST", expected=200):
        return request(API + path, anon, token, body, method, expected)

    if closed:
        settings = request(API + "/auth/v1/settings", anon)
        assert settings["disable_signup"]
        address = f"daynu-closed-{uuid4().hex}@example.com"
        denied = api("/auth/v1/signup", {"email": address, "password": uuid4().hex}, expected=422)
        assert denied["error_code"] == "signup_disabled"
        assert psql(f"select count(*) from auth.users where email = '{address}'") == "0"
        print("Closed Auth signup denied the request and created no user.")
        return

    def code_for(address, exclude=None, locale="en", recovery=False):
        for _ in range(20):
            mailbox = request(MAIL + "/api/v1/search?" + urlencode({"query": "to:" + address}))
            for candidate in mailbox.get("messages") or []:
                headings = {
                    "en": ("Your Daynu code", "Recover your Daynu account"),
                    "es": ("Tu código de Daynu", "Recupera tu cuenta de Daynu"),
                    "ca": ("El teu codi de Daynu", "Recupera el teu compte de Daynu"),
                }
                subject = headings[locale][int(recovery)]
                if candidate["Subject"] != subject:
                    continue
                message = request(MAIL + "/api/v1/message/" + candidate["ID"])
                html = message["HTML"]
                assert f'<html lang="{locale}">' in html and subject in html
                match = re.search(r"<strong>([0-9]{6})</strong>", html)
                assert match, "Expected a six-digit code in the local template"
                if match[1] != exclude:
                    return match[1]
            time.sleep(0.5)
        raise AssertionError("Expected email did not arrive in Mailpit")

    def verify(address, kind, locale="en"):
        token = code_for(address, locale=locale, recovery=kind == "recovery")
        wrong = f"{(int(token) + 1) % 1000000:06d}"
        api("/auth/v1/verify", {"email": address, "token": wrong, "type": kind}, expected=403)
        return api("/auth/v1/verify", {"email": address, "token": token, "type": kind})

    def sign_in(address, password, expected=200):
        return api("/auth/v1/token?grant_type=password", {"email": address, "password": password}, expected=expected)

    email = f"daynu-auth-{uuid4().hex}@example.com"
    legacy = f"daynu-auth-{uuid4().hex}@example.com"
    expiry_email = f"daynu-auth-{uuid4().hex}@example.com"
    catalan_email = f"daynu-auth-{uuid4().hex}@example.com"
    password = uuid4().hex
    new_password = uuid4().hex

    settings = psql("select enabled::text || ',' || invited_only::text from social_private.settings")
    enabled, invited_only = settings.split(",")
    assert enabled in ("true", "false") and invited_only in ("true", "false")

    try:
        api("/auth/v1/signup", {"email": email, "password": "short"}, expected=(400, 422))
        unconfirmed = api("/auth/v1/signup", {"email": email, "password": password,
                                             "data": {"locale": "es", "retained": "keep"}})
        assert "access_token" not in unconfirmed
        sign_in(email, password, expected=400)
        verified = verify(email, "email", "es")
        owner = verified["user"]["id"]
        duplicate = api("/auth/v1/signup", {"email": email, "password": new_password})
        assert "access_token" not in duplicate
        assert psql(f"select count(*) from auth.users where email = '{email}'") == "1"
        sign_in(email, new_password, expected=400)
        current = sign_in(email, password)
        assert current["user"]["id"] == owner
        refreshed = api("/auth/v1/token?grant_type=refresh_token", {"refresh_token": current["refresh_token"]})
        assert refreshed["user"]["id"] == owner
        access = refreshed["access_token"]
        metadata = api("/auth/v1/user", None, access, method="GET")
        assert metadata["user_metadata"]["locale"] == "es"
        metadata = api("/auth/v1/user", {"data": {"locale": "ca"}}, access, method="PUT")
        assert metadata["id"] == owner and metadata["user_metadata"]["retained"] == "keep"
        assert metadata["user_metadata"]["locale"] == "ca"
        api("/auth/v1/recover", {"email": email})
        assert verify(email, "recovery", "ca")["user"]["id"] == owner

        api("/auth/v1/signup", {"email": catalan_email, "password": password, "data": {"locale": "ca"}})
        assert verify(catalan_email, "email", "ca")["user"]["id"]
        psql("update social_private.settings set enabled=true, invited_only=true")
        status = api("/rest/v1/rpc/daynu_social_status", {}, access)
        assert status["invited_only"] and not status["eligible"]
        psql("update social_private.settings set invited_only=false")
        status = api("/rest/v1/rpc/daynu_social_status", {}, access)
        assert status["eligible"] and not status["has_profile"]
        assert api("/rest/v1/rpc/daynu_save_profile", {
            "p_alias": "qa_" + owner[:8], "p_display_name": "Daynu Test", "p_avatar": None,
            "p_visibility": "private", "p_discoverable": False
        }, access) == owner
        psql("update social_private.settings set enabled=false")
        assert not api("/rest/v1/rpc/daynu_social_status", {}, access)["eligible"]

        api("/auth/v1/otp", {"email": legacy, "create_user": True})
        previous = verify(legacy, "email")
        previous_id = previous["user"]["id"]
        previous = api("/auth/v1/token?grant_type=refresh_token",
                       {"refresh_token": previous["refresh_token"]})
        assert previous["user"]["id"] == previous_id
        recovery = api("/auth/v1/recover", {"email": legacy})
        assert api("/auth/v1/recover", {"email": f"unknown-{uuid4().hex}@example.com"}) == recovery
        recovered = verify(legacy, "recovery")
        assert recovered["user"]["id"] == previous_id
        api("/auth/v1/user", {"password": new_password}, recovered["access_token"], method="PUT")
        assert sign_in(legacy, new_password)["user"]["id"] == previous_id
        assert api("/auth/v1/token?grant_type=refresh_token",
                   {"refresh_token": recovered["refresh_token"]})["user"]["id"] == previous_id
        api("/auth/v1/token?grant_type=refresh_token", {"refresh_token": previous["refresh_token"]}, expected=400)
        api("/auth/v1/signup", {"email": expiry_email, "password": password, "data": {"locale": "xx"}})
        expired = code_for(expiry_email)
        psql(f"update auth.users set confirmation_sent_at = now() - interval '11 minutes' where email = '{expiry_email}'; "
             "update auth.one_time_tokens set created_at = now() - interval '11 minutes', "
             "updated_at = now() - interval '11 minutes', expires_at = now() - interval '1 minute' "
             f"where user_id = (select id from auth.users where email = '{expiry_email}')")
        api("/auth/v1/verify", {"email": expiry_email, "token": expired, "type": "email"}, expected=403)
        api("/auth/v1/resend", {"email": expiry_email, "type": "signup"})
        fresh = code_for(expiry_email, exclude=expired)
        api("/auth/v1/verify", {"email": expiry_email, "token": fresh, "type": "email"})
        print("Registration, duplicates, email verification, expired code, resend, password login, refresh and OTP recovery passed.")
    finally:
        psql(f"delete from auth.users where email in ('{email}', '{legacy}', '{expiry_email}', '{catalan_email}'); "
             f"update social_private.settings set enabled={enabled}, invited_only={invited_only}")


if __name__ == "__main__":
    run(closed="--closed" in sys.argv[1:])

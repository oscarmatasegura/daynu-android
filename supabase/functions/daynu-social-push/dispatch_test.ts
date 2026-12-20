import { handlePush } from "./dispatch.ts";

Deno.test("push dispatch requires the internal secret and sends generic data only", async () => {
  const key = await crypto.subtle.generateKey({
    name: "RSASSA-PKCS1-v1_5",
    modulusLength: 2048,
    publicExponent: new Uint8Array([1, 0, 1]),
    hash: "SHA-256",
  }, true, ["sign", "verify"]);
  const encoding = new Uint8Array(await crypto.subtle.exportKey("pkcs8", key.privateKey));
  const credentials = {
    client_email: "local@example.invalid",
    private_key: "-----BEGIN PRIVATE KEY-----\n" + btoa(String.fromCharCode(...encoding)) + "\n-----END PRIVATE KEY-----",
    project_id: "daynu-fixture",
  };
  const environment = {
    DAYNU_PUSH_SECRET: "fixture-secret",
    DAYNU_FIREBASE_SERVICE_ACCOUNT: JSON.stringify(credentials),
    SUPABASE_URL: "https://supabase.invalid",
    SUPABASE_SERVICE_ROLE_KEY: "fixture-service-key",
  };
  const oldEnvironment = Object.fromEntries(Object.keys(environment).map((name) => [name, Deno.env.get(name)]));
  const originalFetch = globalThis.fetch;
  const calls: string[] = [];
  const target = { recipient: "recipient-id", installation: "installation-id", category: "messages", token: "target-token" };
  try {
    for (const [name, value] of Object.entries(environment)) Deno.env.set(name, value);
    globalThis.fetch = async (url, init) => {
      const path = String(url);
      calls.push(path);
      if (path === "https://oauth2.googleapis.com/token") {
        const assertion = (init?.body as URLSearchParams).get("assertion");
        if (assertion?.split(".").length !== 3) throw new Error("Expected signed JWT");
        return Response.json({ access_token: "fixture-access" });
      }
      if (path.endsWith("/daynu_claim_social_push")) return Response.json([target]);
      if (path.endsWith("/messages:send")) {
        const payload = JSON.parse(String(init?.body)).message;
        if (payload.token !== target.token || payload.notification || payload.data.category !== target.category ||
          payload.data.installation !== target.installation || payload.data.recipient !== target.recipient ||
          Object.keys(payload.data).length !== 3) throw new Error("Unexpected FCM payload");
        return Response.json({ name: "fixture-result" });
      }
      throw new Error("Unexpected network request");
    };

    const request = (secret: string) => new Request("https://edge.invalid", {
      method: "POST",
      headers: { "x-daynu-push-secret": secret },
    });
    const denied = await handlePush(request("wrong-secret"));
    if (denied.status !== 401 || calls.length !== 0) throw new Error("Unauthorized request accessed downstream");
    const response = await handlePush(request(environment.DAYNU_PUSH_SECRET));
    const result = await response.json();
    if (response.status !== 200 || result.sent !== 1 || calls.slice().length !== 3) throw new Error("Push dispatch failed");
  } finally {
    globalThis.fetch = originalFetch;
    for (const [name, value] of Object.entries(oldEnvironment)) {
      if (value === undefined) Deno.env.delete(name);
      else Deno.env.set(name, value);
    }
  }
});

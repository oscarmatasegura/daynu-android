const oauthUrl = "https://oauth2.googleapis.com/token";
const scope = "https://www.googleapis.com/auth/firebase.messaging";

type Target = { recipient: string; installation: string; category: "messages" | "activity"; token: string };
type Credential = { client_email: string; private_key: string; project_id: string };

function encode(bytes: Uint8Array) {
  return btoa(String.fromCharCode(...bytes)).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function segment(value: unknown) {
  return encode(new TextEncoder().encode(JSON.stringify(value)));
}

async function sameSecret(actual: string, expected: string) {
  const encoder = new TextEncoder();
  const hash = (value: string) => crypto.subtle.digest("SHA-256", encoder.encode(value));
  const [left, right] = await Promise.all([hash(actual), hash(expected)]);
  const a = new Uint8Array(left);
  const b = new Uint8Array(right);
  return a.reduce((difference, byte, index) => difference | (byte ^ b[index]), 0) === 0;
}

async function accessToken(credential: Credential): Promise<string> {
  const seconds = Math.floor(Date.now() / 1000);
  const assertion = segment({ alg: "RS256", typ: "JWT" }) + "." +
    segment({ iss: credential.client_email, scope, aud: oauthUrl, iat: seconds, exp: seconds + 3300 });
  const pkcs8 = Uint8Array.from(atob(credential.private_key.replace(/-----[^-]+-----|\s/g, "")), (c) => c.charCodeAt(0));
  const algorithm = { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" };
  const key = await crypto.subtle.importKey("pkcs8", pkcs8, algorithm, false, ["sign"]);
  const signature = await crypto.subtle.sign(algorithm, key, new TextEncoder().encode(assertion));
  const response = await fetch(oauthUrl, {
    method: "POST",
    body: new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion: assertion + "." + encode(new Uint8Array(signature)),
    }),
    signal: AbortSignal.timeout(8000),
  });
  if (!response.ok) throw new Error("OAuth rejected");
  const result = await response.json();
  if (typeof result.access_token !== "string") throw new Error("Missing OAuth token");
  return result.access_token;
}

async function serviceRpc(name: string, params: Record<string, unknown> = {}) {
  const key = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  const url = Deno.env.get("SUPABASE_URL");
  if (!url || !key) throw new Error("Supabase configuration missing");
  const response = await fetch(`${url}/rest/v1/rpc/${name}`, {
    method: "POST",
    headers: { apikey: key, Authorization: `Bearer ${key}`, "Content-Type": "application/json" },
    body: JSON.stringify(params),
    signal: AbortSignal.timeout(8000),
  });
  if (!response.ok) throw new Error("Push storage unavailable");
  return response.status === 204 ? null : await response.json();
}

async function deliver(project: string, oauth: string, target: Target) {
  const response = await fetch(`https://fcm.googleapis.com/v1/projects/${encodeURIComponent(project)}/messages:send`, {
    method: "POST",
    headers: { Authorization: `Bearer ${oauth}`, "Content-Type": "application/json" },
    body: JSON.stringify({
      message: {
        token: target.token,
        data: { recipient: target.recipient, installation: target.installation, category: target.category },
        android: { ttl: "120s", priority: "NORMAL", collapse_key: target.category },
      },
    }),
    signal: AbortSignal.timeout(8000),
  });
  if (response.ok) return true;
  if (response.status === 404) {
    const result = await response.json();
    if (result.error?.details?.some((entry: { errorCode?: string }) => entry.errorCode === "UNREGISTERED")) {
      await serviceRpc("daynu_discard_push_token", { p_token: target.token });
    }
  }
  return false;
}

export async function handlePush(request: Request) {
  const secret = Deno.env.get("DAYNU_PUSH_SECRET");
  if (request.method !== "POST" || !secret || !await sameSecret(request.headers.get("x-daynu-push-secret") || "", secret)) {
    return new Response(null, { status: 401 });
  }
  const value = Deno.env.get("DAYNU_FIREBASE_SERVICE_ACCOUNT");
  if (!value) return new Response(null, { status: 503 });
  try {
    const credential: Credential = JSON.parse(value);
    const project = Deno.env.get("DAYNU_FIREBASE_PROJECT") || credential.project_id;
    if (!project) return new Response(null, { status: 503 });
    const oauth = await accessToken(credential);
    const targets: Target[] = await serviceRpc("daynu_claim_social_push");
    const results = await Promise.allSettled(targets.map((target) => deliver(project, oauth, target)));
    const sent = results.filter((result) => result.status === "fulfilled" && result.value).length;
    return Response.json({ claimed: targets.length, sent });
  } catch {
    return new Response(null, { status: 503 });
  }
}

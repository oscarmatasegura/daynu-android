import jpeg from "npm:jpeg-js@0.4.4";

const project = Deno.env.get("SUPABASE_URL")!;
const serviceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!;
const bucket = "daynu-social";
const uuid = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;
const maxUpload = 1024 * 1024;
const noStore = { "Cache-Control": "private, no-store" };

class RequestError extends Error {
  constructor(readonly status: number, message: string) { super(message); }
}

function json(value: unknown, status = 200) {
  return Response.json(value, { status, headers: noStore });
}

async function service(path: string, options: RequestInit = {}, authorization = `Bearer ${serviceKey}`) {
  const headers = new Headers(options.headers);
  headers.set("apikey", serviceKey);
  headers.set("Authorization", authorization);
  return await fetch(project + path, { ...options, headers, signal: AbortSignal.timeout(20_000) });
}

async function rpc(name: string, args: Record<string, unknown>) {
  const response = await service(`/rest/v1/rpc/${name}`, {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(args),
  });
  if (!response.ok) throw new Error(`RPC ${name}: ${response.status}`);
  return response.status === 204 ? null : await response.json();
}

async function caller(request: Request) {
  const authorization = request.headers.get("Authorization");
  if (!authorization?.startsWith("Bearer ")) throw new RequestError(401, "sign_in_required");
  const response = await service("/auth/v1/user", {}, authorization);
  if (!response.ok) throw new RequestError(401, "sign_in_required");
  const user = await response.json();
  if (typeof user.id !== "string" || !uuid.test(user.id)) throw new RequestError(401, "sign_in_required");
  return { id: user.id as string, jwt: authorization.slice("Bearer ".length) };
}

async function readUpload(request: Request) {
  const reader = request.body?.getReader();
  if (!reader || request.headers.get("Content-Type") !== "image/jpeg") {
    throw new RequestError(415, "jpeg_required");
  }
  const buffer = new Uint8Array(maxUpload);
  let length = 0;
  const expires = Date.now() + 30_000;
  const timer = setTimeout(() => void reader.cancel(), 30_000);
  try {
    while (true) {
      const { value, done } = await reader.read();
      if (Date.now() >= expires) throw new RequestError(408, "upload_timeout");
      if (done) break;
      if (value.length + length > buffer.length) throw new RequestError(413, "image_too_large");
      buffer.set(value, length);
      length += value.length;
    }
  } finally {
    clearTimeout(timer);
    await reader.cancel().catch(() => {});
  }
  return buffer.subarray(0, length);
}

function encodePhotos(input: Uint8Array) {
  try {
    const raw = jpeg.decode(input, { useTArray: true, maxResolutionInMP: 3, maxMemoryUsageInMB: 35 });
    if (raw.width < 1 || raw.height < 1 || Math.max(raw.width, raw.height) > 1440) throw new Error("dimensions");
    const ratio = Math.min(1, 360 / Math.max(raw.width, raw.height));
    const width = Math.max(1, Math.round(raw.width * ratio));
    const height = Math.max(1, Math.round(raw.height * ratio));
    const data = new Uint8Array(width * height * 4);
    for (let y = 0; y < height; y++) {
      for (let x = 0; x < width; x++) {
        const pixel = (Math.min(raw.height - 1, Math.floor(y / ratio)) * raw.width +
          Math.min(raw.width - 1, Math.floor(x / ratio))) * 4;
        data.set(raw.data.subarray(pixel, pixel + 4), (y * width + x) * 4);
      }
    }
    // Encoding from pixels discards metadata including EXIF and location.
    const photo = jpeg.encode({ data: raw.data, width: raw.width, height: raw.height }, 77).data;
    const thumb = jpeg.encode({ data, width, height }, 73).data;
    if (photo.length > maxUpload || thumb.length > 262_144) throw new Error("encoded size");
    return { photo, thumb };
  } catch {
    throw new RequestError(422, "invalid_photo");
  }
}

function objectPath(id: string, variant: "photo" | "thumb") {
  return `${id}/${variant}.jpg`;
}

async function upload(request: Request, viewer: string, id: string) {
  const reservation = await rpc("daynu_reserve_media", { p_viewer: viewer, p_id: id });
  if (!reservation) throw new RequestError(404, "unavailable");
  if (reservation.ready) return json({ ready: true });
  if (reservation.busy) throw new RequestError(409, "upload_in_progress");
  try {
    const { photo, thumb } = encodePhotos(await readUpload(request));
    for (const [variant, bytes] of [["photo", photo], ["thumb", thumb]] as const) {
      const response = await service(`/storage/v1/object/${bucket}/${objectPath(id, variant)}`, {
        method: "POST", headers: { "Content-Type": "image/jpeg", "x-upsert": "true", "Cache-Control": "no-store" },
        body: new Uint8Array(bytes).buffer,
      });
      if (!response.ok) throw new Error(`Storage upload: ${response.status}`);
    }
    if (!await rpc("daynu_complete_media", {
      p_id: id, p_lease: reservation.lease, p_photo: photo.length, p_thumbnail: thumb.length,
    })) throw new RequestError(409, "draft_changed");
    return json({ ready: true });
  } finally {
    await rpc("daynu_release_media", { p_id: id, p_lease: reservation.lease });
  }
}

async function download(viewer: string, id: string, variant: "photo" | "thumb") {
  if (!await rpc("daynu_authorize_media", { p_viewer: viewer, p_id: id })) {
    throw new RequestError(404, "unavailable");
  }
  const response = await service(`/storage/v1/object/authenticated/${bucket}/${objectPath(id, variant)}`);
  if (!response.ok) throw new RequestError(response.status === 404 ? 404 : 503, "unavailable");
  return new Response(response.body, { headers: { ...noStore, "Content-Type": "image/jpeg" } });
}

async function cleanup(owner: string | null) {
  const jobs: { kind: "media" | "account"; target_id: string }[] =
    await rpc("daynu_cleanup_batch", { p_owner: owner });
  let completed = 0;
  for (const job of jobs) {
    if (!uuid.test(job.target_id)) continue;
    const response = job.kind === "media"
      ? await service(`/storage/v1/object/${bucket}`, {
        method: "DELETE", headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ prefixes: [objectPath(job.target_id, "photo"), objectPath(job.target_id, "thumb")] }),
      })
      : await service(`/auth/v1/admin/users/${job.target_id}`, { method: "DELETE" });
    if (!response.ok && !(job.kind === "account" && response.status === 404)) continue;
    await rpc("daynu_finish_cleanup", { p_kind: job.kind, p_id: job.target_id });
    completed++;
  }
  return completed;
}

function hasRecentOtp(jwt: string) {
  try {
    const payload = jwt.split(".")[1].replaceAll("-", "+").replaceAll("_", "/");
    const { amr } = JSON.parse(atob(payload));
    const now = Date.now() / 1000;
    return Array.isArray(amr) && amr.some(({ method, timestamp }) =>
      method === "otp" && Number.isFinite(timestamp) && timestamp <= now + 30 && now - timestamp < 300);
  } catch {
    return false;
  }
}

async function maintenanceAllowed(request: Request) {
  const secret = Deno.env.get("DAYNU_MAINTENANCE_TOKEN");
  const provided = request.headers.get("x-daynu-maintenance");
  if (!secret || !provided || provided.length > 512) return false;
  const enc = new TextEncoder();
  const key = await crypto.subtle.importKey("raw", enc.encode(secret), { name: "HMAC", hash: "SHA-256" }, false, ["verify", "sign"]);
  const message = enc.encode("daynu-social-maintenance");
  const suppliedKey = await crypto.subtle.importKey("raw", enc.encode(provided), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  return await crypto.subtle.verify("HMAC", key, await crypto.subtle.sign("HMAC", suppliedKey, message), message);
}

Deno.serve(async (request) => {
  try {
    const url = new URL(request.url);
    const action = url.searchParams.get("action");
    if (action === "maintenance" && request.method === "POST") {
      if (!await maintenanceAllowed(request)) throw new RequestError(401, "unauthorized");
      return json({ completed: await cleanup(null) });
    }
    const user = await caller(request);
    if (action === "delete-account" && request.method === "POST") {
      if (!hasRecentOtp(user.jwt)) throw new RequestError(403, "recent_otp_required");
      await rpc("daynu_begin_account_delete", { p_user: user.id });
      // The request is durable before attempting work that can fail in another service.
      await cleanup(user.id).catch(() => {});
      return json({ accepted: true }, 202);
    }
    const post = url.searchParams.get("post")?.toLowerCase();
    if (!post || !uuid.test(post)) throw new RequestError(400, "post_required");
    if (action === "upload" && request.method === "POST") return await upload(request, user.id, post);
    if (action === "download" && request.method === "GET") {
      return await download(user.id, post, url.searchParams.get("variant") === "photo" ? "photo" : "thumb");
    }
    throw new RequestError(404, "unavailable");
  } catch (error) {
    if (error instanceof RequestError) return json({ error: error.message }, error.status);
    console.error(error instanceof Error ? error.message : "Unknown Daynu social error");
    return json({ error: "temporarily_unavailable" }, 503);
  }
});

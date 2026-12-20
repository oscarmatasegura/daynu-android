import assert from "node:assert/strict";

const base = process.argv[2] || "http://127.0.0.1:8794";
const code = "0123456789abcdef0123456789abcdef";
const pages = new Map([
  ["/", /Every day, something nu\./],
  ["/download/", /distribución privada|distribuye de forma privada/],
  ["/privacy/", /Información provisional/],
  ["/terms/", /página provisional/],
  ["/support/", /Soporte/],
  ["/recover/", /código de seis dígitos/],
  ["/delete-account/", /Eliminar/],
  ["/invite/", /id="invite-code"/],
  [`/invite/${code}`, /id="invite-code"/],
]);
for (const [path, content] of pages) {
  const response = await fetch(new URL(path, base));
  assert.equal(response.status, 200, path);
  assert.match(response.headers.get("content-security-policy") || "", /frame-ancestors 'none'/, path);
  assert.equal(response.headers.get("referrer-policy"), "no-referrer", path);
  if (path.startsWith("/invite/")) {
    assert.equal(response.headers.get("cache-control"), "no-store", path);
    assert.match(response.headers.get("x-robots-tag") || "", /noindex/, path);
  }
  const body = await response.text();
  assert.match(body, content, path);
  if (path === "/support/") {
    const addresses = [...body.matchAll(/href="\/cdn-cgi\/l\/email-protection#([0-9a-f]+)"/gi)].map(([, hex]) => {
      const [key, ...bytes] = Buffer.from(hex, "hex");
      return String.fromCharCode(...bytes.map((byte) => byte ^ key));
    });
    assert.ok(body.includes("mailto:support@daynu.app") || addresses.includes("support@daynu.app"), path);
  }
  assert.doesNotMatch(body, /play\.google\.com|href="[^"]+\.apk(?:[?"'])/i, path);
  if (["/download/", "/privacy/", "/terms/", "/support/", "/recover/"].includes(path)) {
    for (const locale of ["en", "es", "ca"]) assert.ok(body.includes(`data-lang-block="${locale}"`), path);
  }
}
const association = await fetch(new URL("/.well-known/assetlinks.json", base), { redirect: "manual" });
assert.equal(association.status, 200);
assert.match(association.headers.get("content-type") || "", /^application\/json\b/);
const [app] = await association.json();
assert.ok(app.relation.includes("delegate_permission/common.handle_all_urls"));
assert.equal(app.target.package_name, "app.daynu");
assert.ok(Array.isArray(app.target.sha256_cert_fingerprints) && app.target.sha256_cert_fingerprints.length >= 1);
for (const fp of app.target.sha256_cert_fingerprints) {
  assert.match(fp, /^([0-9A-F]{2}:){31}[0-9A-F]{2}$/);
}
assert.equal((await fetch(new URL("/daynu-web-missing", base))).status, 404);
if (new URL(base).origin === "https://daynu.app") {
  for (const [source, target] of [
    ["http://daynu.app/", "https://daynu.app/"],
    ["https://www.daynu.app/support/?check=1", "https://daynu.app/support/?check=1"],
  ]) {
    const redirect = await fetch(source, { redirect: "manual" });
    assert.equal(redirect.status, 301, source);
    assert.equal(redirect.headers.get("location"), target, source);
  }
}
console.log("Daynu web routes, headers, locales and Android signing association checked.");

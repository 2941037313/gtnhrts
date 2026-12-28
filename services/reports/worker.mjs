// Public ingestion only. Review the rows in the account's private D1 Studio.
const MAX_BYTES = 48 * 1024
const limits = {
  version: 64, gregtech: 64, type: 64, reason: 768, location: 256, context: 1024,
  events: 12000, inventory: 12000, details: 12000, trace: 2400
}
const fields = Object.keys(limits)
const expiry = "DELETE FROM reports WHERE received_utc < datetime('now', '-30 days')"

function reply(status, data = {}) {
  return Response.json(data, { status, headers: { "Cache-Control": "no-store" } })
}

async function readReport(request) {
  // A request without Content-Length is subject to the same byte limit.
  if (!request.body) return null
  const reader = request.body.getReader()
  const bytes = new Uint8Array(MAX_BYTES)
  let size = 0
  try {
    for (;;) {
      const { value, done } = await reader.read()
      if (done) break
      if (value.length > MAX_BYTES - size) {
        await reader.cancel()
        return null
      }
      bytes.set(value, size)
      size += value.length
    }
    const value = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(bytes.subarray(0, size)))
    if (!value || value.schema !== 1 || Object.keys(value).length !== fields.length + 1) return null
    for (const field of fields) {
      const text = value[field]
      if (typeof text !== "string" || text.length > limits[field] || text.includes("\0")) return null
    }
    if (!value.type.trim() || !value.reason.trim() || !value.version.trim()) return null
    return value
  } catch {
    return null
  }
}

export default {
  async fetch(request, env) {
    const path = new URL(request.url).pathname
    if (path === "/health" && request.method === "GET") return reply(200, { schema: 1 })
    if (path !== "/v1/reports") return reply(404)
    if (request.method !== "POST") return reply(405)
    if (request.headers.get("Content-Type")?.split(";")[0].trim().toLowerCase() !== "application/json")
      return reply(415)
    if (Number(request.headers.get("Content-Length")) > MAX_BYTES) return reply(413)
    try {
      // Per-location budget. Never use a player ID, IP address or a client secret.
      if (!(await env.LIMITER.limit({ key: "reports" })).success) return reply(429)
      const report = await readReport(request)
      if (!report) return reply(400)
      const values = fields.map(name => report[name])
      const insert = env.DB.prepare("INSERT INTO reports (" + fields.join(",") + ") VALUES (" +
        fields.map(() => "?").join(",") + ") RETURNING id").bind(...values)
      // A bound on the row count also bounds storage if many clients report at once.
      const trim = env.DB.prepare("DELETE FROM reports WHERE id <= (SELECT max(id) - 6000 FROM reports)")
      const [result] = await env.DB.batch([insert, trim])
      return reply(201, { id: result.results[0].id })
    } catch {
      return reply(503)
    }
  },
  async scheduled(_event, env) {
    await env.DB.prepare(expiry).run()
  }
}

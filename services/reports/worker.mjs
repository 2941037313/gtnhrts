// Public ingestion only. Review the rows in the account's private D1 Studio.
const MAX_BYTES = 48 * 1024
const MAX_ARCHIVE = 512 * 1024
const MAX_BASE64 = Math.ceil(MAX_ARCHIVE / 3) * 4
const MAX_BODY = MAX_BYTES + MAX_BASE64 + 13 // ,"archive":""
const limits = {
  version: 64, gregtech: 64, type: 64, reason: 768, location: 256, context: 1024,
  events: 12000, inventory: 12000, details: 12000, trace: 2400
}
const fields = Object.keys(limits)
const expiry = "DELETE FROM reports WHERE received_utc < datetime('now', '-30 days')"

function reply(status, data = {}) {
  return Response.json(data, { status, headers: { "Cache-Control": "no-store" } })
}

function decodeArchive(encoded) {
  if (encoded.length > MAX_BASE64 || encoded.length % 4) return null
  const binary = atob(encoded)
  if (binary.length > MAX_ARCHIVE || binary.charCodeAt(0) !== 0x1f || binary.charCodeAt(1) !== 0x8b ||
      btoa(binary) !== encoded) return null
  const bytes = new Uint8Array(binary.length)
  for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i)
  return bytes
}

async function readReport(request) {
  // A request without Content-Length is subject to the same byte limit.
  if (!request.body) return null
  const reader = request.body.getReader()
  const bytes = new Uint8Array(MAX_BODY)
  let size = 0
  try {
    for (;;) {
      const { value, done } = await reader.read()
      if (done) break
      if (value.length > MAX_BODY - size) {
        await reader.cancel()
        return null
      }
      bytes.set(value, size)
      size += value.length
    }
    const value = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(bytes.subarray(0, size)))
    if (!value || (value.schema !== 1 && value.schema !== 2)) return null
    if (value.schema === 1 && Number(request.headers.get("Content-Length")) > MAX_BYTES) return 413
    const attached = value.schema === 2 && Object.hasOwn(value, "archive")
    if (Object.keys(value).length !== fields.length + 1 + Number(attached)) return null
    if (attached && typeof value.archive !== "string") return null
    if (size > MAX_BYTES + (attached ? 13 + value.archive.length : 0)) return null
    for (const field of fields) {
      const text = value[field]
      if (typeof text !== "string" || text.length > limits[field] || text.includes("\0")) return null
    }
    if (!value.type.trim() || !value.reason.trim() || !value.version.trim()) return null
    if (attached && value.archive !== "") {
      const archive = decodeArchive(value.archive)
      if (!archive) return null
      value.archive = archive
    }
    return value
  } catch {
    return null
  }
}

export default {
  async fetch(request, env) {
    const path = new URL(request.url).pathname
    if (path === "/health" && request.method === "GET") return reply(200, { schema: 2 })
    if (path !== "/v1/reports") return reply(404)
    if (request.method !== "POST") return reply(405)
    if (request.headers.get("Content-Type")?.split(";")[0].trim().toLowerCase() !== "application/json")
      return reply(415)
    if (Number(request.headers.get("Content-Length")) > MAX_BODY) return reply(413)
    try {
      // Per-location budget. Never use a player ID, IP address or a client secret.
      if (!(await env.LIMITER.limit({ key: "reports" })).success) return reply(429)
      const report = await readReport(request)
      if (report === 413) return reply(413)
      if (!report) return reply(400)
      const values = fields.map(name => report[name])
      const insert = env.DB.prepare("INSERT INTO reports (" + fields.join(",") + ") VALUES (" +
        fields.map(() => "?").join(",") + ") RETURNING id").bind(...values)
      // A bound on the row count also bounds storage if many clients report at once.
      const trim = env.DB.prepare("DELETE FROM reports WHERE id <= (SELECT max(id) - 6000 FROM reports)")
      const statements = [insert]
      if (report.archive) {
        // D1 executes the batch in one transaction. No other insert can change max(id) here.
        statements.push(env.DB.prepare("INSERT INTO report_archives (report_id, byte_size, archive_gz) " +
          "SELECT max(id), ?, ? FROM reports").bind(report.archive.length, report.archive))
        statements.push(env.DB.prepare("DELETE FROM report_archives WHERE report_id <= " +
          "(SELECT report_id FROM report_archives ORDER BY report_id DESC LIMIT 1 OFFSET 500)"))
      }
      statements.push(trim)
      const [result] = await env.DB.batch(statements)
      return reply(201, { id: result.results[0].id })
    } catch {
      return reply(503)
    }
  },
  async scheduled(_event, env) {
    await env.DB.batch([
      env.DB.prepare("DELETE FROM report_archives WHERE received_utc < datetime('now', '-30 days')"),
      env.DB.prepare(expiry)
    ])
  }
}

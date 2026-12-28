import { gzipSync } from "node:zlib"
import { DatabaseSync } from "node:sqlite"
import { readFileSync } from "node:fs"
import { test } from "node:test"
import assert from "node:assert/strict"
import worker from "./worker.mjs"

const sample = {
  schema: 1, version: "test", gregtech: "5.test", type: "合成执行",
  reason: "固化器需要 144 L", location: "dim=1 player=(1,2,3)", context: "test:glass_tube",
  events: "slot=15 cursor=cell", inventory: "bag[3]=cell 576 L", details: "fixture", trace: ""
}

function service(t) {
  const db = new DatabaseSync(":memory:")
  t.after(() => db.close())
  db.exec(readFileSync(new URL("./schema.sql", import.meta.url), "utf8"))
  const env = {
    DB: {
      prepare(sql) {
        const stmt = db.prepare(sql)
        return {
          bind: (...values) => ({ all: () => stmt.all(...values) }),
          all: () => stmt.all(), run: () => stmt.run()
        }
      },
      batch: queries => queries.map(stmt => ({ results: stmt.all() }))
    },
    LIMITER: { limit: () => ({ success: true }) }
  }
  function submit(report, contentType = "application/json") {
    return worker.fetch(new Request("https://test.invalid/v1/reports", {
      method: "POST", body: JSON.stringify(report), headers: { "Content-Type": contentType }
    }), env)
  }
  return { db, env, submit }
}

test("private reports can be written and never retrieved through the public endpoint", async t => {
  const { db, env, submit } = service(t)
  const response = await submit({ ...sample, reason: "'); DROP TABLE reports; --" }, "application/json; charset=utf-8")
  assert.equal(response.status, 201)
  assert.deepEqual(await response.json(), { id: 1 })
  assert.equal(db.prepare("SELECT 任务 FROM recent_reports").get().任务, sample.context)
  assert.equal(db.prepare("SELECT inventory FROM reports").get().inventory, sample.inventory)
  for (const path of ["/v1/reports", "/v1/reports/1", "/", "/reports"]) {
    const response = await worker.fetch(new Request("https://test.invalid" + path), env)
    assert.ok([404, 405].includes(response.status))
    assert.deepEqual(await response.json(), {})
  }
})

test("unknown fields, oversized payloads, bad types and rate-limited requests never reach D1", async t => {
  const { db, env, submit } = service(t)
  for (const bad of [null, {}, { ...sample, playerName: "test" }, { ...sample, events: [] },
    { ...sample, reason: " " }, { ...sample, context: "a".repeat(1025) },
    { ...sample, details: "甲".repeat(10000), events: "乙".repeat(10000) }]) {
    assert.equal((await submit(bad)).status, 400)
  }
  assert.equal((await submit(sample, "text/plain")).status, 415)
  env.LIMITER.limit = () => ({ success: false })
  assert.equal((await submit(sample)).status, 429)
  assert.equal(db.prepare("SELECT count(*) AS n FROM reports").get().n, 0)
})

test("expiry removes only old rows and storage has a hard cap", async t => {
  const { db, env, submit } = service(t)
  await submit(sample)
  db.exec("UPDATE reports SET received_utc = datetime('now', '-31 days')")
  await submit(sample)
  await worker.scheduled({}, env)
  assert.equal(db.prepare("SELECT count(*) AS n FROM reports").get().n, 1)
  db.exec("UPDATE reports SET id=6002")
  await submit(sample)
  db.exec("UPDATE reports SET id=1 WHERE id=6002")
  await submit(sample)
  assert.equal(db.prepare("SELECT min(id) AS n FROM reports").get().n, 6003)
})

test("D1 errors do not echo the submitted content or database internals", async t => {
  const { env, submit } = service(t)
  env.DB.batch = () => { throw new Error("private") }
  const response = await submit(sample)
  assert.equal(response.status, 503)
  assert.deepEqual(await response.json(), {})
})

const gzip = gzipSync('{"actions":[]}')
const archived = { ...sample, schema: 2, archive: gzip.toString("base64") }

test("migration keeps old rows, accepts both formats and links only nonempty archives", async t => {
  const { db, env, submit } = service(t)
  db.exec("DROP VIEW recent_reports; DROP TABLE report_archives; CREATE VIEW recent_reports AS SELECT id FROM reports")
  assert.equal((await submit(sample)).status, 201)
  for (let i = 0; i < 2; i++) db.exec(readFileSync(new URL("./schema.sql", import.meta.url), "utf8"))
  for (const report of [{ ...sample, schema: 2 }, { ...archived, archive: "" }, archived]) {
    assert.equal((await submit(report)).status, 201)
  }
  assert.deepEqual(db.prepare("SELECT 编号, 含生产记录 FROM recent_reports").all()
    .map(r => [r.编号, r.含生产记录]), [[4, 1], [3, 0], [2, 0], [1, 0]])
  const row = db.prepare("SELECT *, typeof(archive_gz) AS storage FROM report_archives").get()
  assert.equal(row.storage, "blob")
  assert.equal(row.byte_size, gzip.length)
  assert.deepEqual(Buffer.from(row.archive_gz), gzip)
  const health = await worker.fetch(new Request("https://test.invalid/health"), env)
  assert.deepEqual(await health.json(), { schema: 2 })
})

test("enforce exact schema, canonical base64, GZIP magic and decoded byte limit", async t => {
  const { db, submit } = service(t)
  const boundary = Buffer.alloc(512 * 1024 + 1)
  gzip.copy(boundary)
  for (const archive of [true, 1, null, {}, [], "AQ==", "H4A=", "/4s=", "!!!!", "H4v=", " H4s=   ",
    boundary.toString("base64")]) {
    assert.equal((await submit({ ...archived, archive })).status, 400)
  }
  for (const bad of [{ ...archived, schema: 1 }, { ...archived, schema: 3 }, { ...archived, extra: 1 },
    { ...sample, schema: 2, name: "x" }, { ...archived, events: "甲".repeat(11000), details: "乙".repeat(9000) }])
    assert.equal((await submit(bad)).status, 400)
  assert.equal(db.prepare("SELECT count(*) AS n FROM reports").get().n, 0)
  const response = await submit({ ...archived, archive: boundary.subarray(0, -1).toString("base64") })
  assert.deepEqual(await response.json(), { id: 1 })
  assert.equal(db.prepare("SELECT byte_size FROM report_archives").get().byte_size, 524288)
})

test("legacy 48 KiB and streamed body limits hold with or without declared lengths", async t => {
  const { env } = service(t)
  const send = (length, declared) => {
    const json = JSON.stringify(sample)
    const body = json + " ".repeat(length - Buffer.byteLength(json))
    const headers = { "Content-Type": "application/json" }
    if (declared) headers["Content-Length"] = String(length)
    return worker.fetch(new Request("https://test.invalid/v1/reports", { method: "POST", body, headers }), env)
  }
  for (const declared of [true, false]) {
    assert.equal((await send(49152, declared)).status, 201)
    assert.equal((await send(49153, declared)).status, declared ? 413 : 400)
    assert.equal((await send(750000, declared)).status, declared ? 413 : 400)
  }
})

test("keep the last 500 archives across sparse report IDs and expire both tables independently", async t => {
  const { db, env, submit } = service(t)
  for (let i = 0; i < 501; i++) {
    assert.equal((await submit(archived)).status, 201)
    assert.equal((await submit(sample)).status, 201)
  }
  const count = table => db.prepare("SELECT count(*) AS n FROM " + table).get().n
  assert.equal(count("reports"), 1002)
  assert.equal(count("report_archives"), 500)
  assert.equal(db.prepare("SELECT min(report_id) AS id FROM report_archives").get().id, 3)
  db.exec("UPDATE report_archives SET received_utc=datetime('now','-31 days') WHERE report_id=3")
  db.exec("UPDATE reports SET received_utc=datetime('now','-31 days') WHERE id=5")
  await worker.scheduled({}, env)
  assert.equal(count("reports"), 1001)
  assert.equal(count("report_archives"), 498)
  assert.equal(db.prepare("SELECT 含生产记录 FROM recent_reports WHERE 编号=3").get().含生产记录, 0)
  assert.equal(db.prepare("SELECT 含生产记录 FROM recent_reports WHERE 编号=1001").get().含生产记录, 1)
})

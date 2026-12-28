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

import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { createServer as createHttpServer } from "node:http";
import vm from "node:vm";
import { fileURLToPath } from "node:url";
import ts from "../../web/node_modules/typescript/lib/typescript.js";
import {
  createServer,
  loadConfigFromFile,
} from "../../web/node_modules/vite/dist/node/index.js";
const source = readFileSync(
  new URL("../../web/src/views/Reservations.vue", import.meta.url),
  "utf8",
);
const adminSource = readFileSync(
  new URL("../../web/src/views/M1Admin.vue", import.meta.url),
  "utf8",
);
const appSource = readFileSync(
  new URL("../../web/src/App.vue", import.meta.url),
  "utf8",
);
function functions(start, end, context) {
  const text = source.slice(source.indexOf(start), source.indexOf(end));
  vm.createContext(context);
  vm.runInContext(
    ts.transpile(text, { target: ts.ScriptTarget.ES2022 }),
    context,
  );
  return context;
}
test("real Vite proxy routes every frontend API to the correct service", async () => {
  const servers = [],
    ports = {};
  let vite;
  try {
    for (const service of ["m1", "m2", "m3"]) {
      const server = createHttpServer((req, res) => {
        res.setHeader("Content-Type", "application/json");
        res.end(
          JSON.stringify({
            service,
            url: req.url,
            method: req.method,
            auth: req.headers.authorization,
          }),
        );
      });
      await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
      servers.push(server);
      ports[service] = server.address().port;
    }
    const { config } = await loadConfigFromFile(
      { command: "serve", mode: "test" },
      fileURLToPath(new URL("../../web/vite.config.ts", import.meta.url)),
    );
    const proxy = {};
    for (const [path, target] of Object.entries(config.server.proxy)) {
      const service = { 8081: "m1", 8082: "m2", 8083: "m3" }[
        new URL(target).port
      ];
      assert.ok(service);
      proxy[path] = `http://127.0.0.1:${ports[service]}`;
    }
    vite = await createServer({
      configFile: false,
      root: fileURLToPath(new URL("../../web", import.meta.url)),
      logLevel: "silent",
      server: { host: "127.0.0.1", port: 0, proxy },
    });
    await vite.listen();
    const base = `http://127.0.0.1:${vite.httpServer.address().port}`;
    const groups = {
      m1: [
        "/rooms",
        "/rooms/room/seats",
        "/reservation-policy",
        "/reservations?page=1&pageSize=20",
        "/reservations/id/check-in",
        "/admin/rooms",
        "/admin/seats",
        "/admin/reservation-policy",
        "/admin/reservation-statistics",
        "/admin/resource-audit-events",
        "/admin/resource-sync-tasks",
        "/admin/audit-trails/WORK_ORDER/work-order-1",
        "/system/m1/version",
      ],
      m2: [
        "/auth/login",
        "/directory/maintenance-workers",
        "/room-applications",
        "/system/m2/version",
      ],
      m3: [
        "/work-orders",
        "/notifications",
        "/admin/audit-events",
        "/system/m3/version",
      ],
    };
    for (const [expected, paths] of Object.entries(groups))
      for (const path of paths) {
        const data = await (
          await fetch(base + "/api/v1" + path, {
            headers: { Authorization: "Bearer test-only" },
          })
        ).json();
        assert.equal(data.service, expected, path);
        assert.equal(data.url, "/api/v1" + path);
        assert.equal(data.auth, "Bearer test-only");
      }
    const post = await (
      await fetch(base + "/api/v1/reservations", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: "{}",
      })
    ).json();
    assert.equal(post.service, "m1");
    assert.equal(post.method, "POST");
  } finally {
    await vite?.close();
    for (const s of servers) {
      s.closeAllConnections();
      await new Promise((resolve) => s.close(resolve));
    }
  }
});
test("reservation list remains usable when policy loading is unavailable", async () => {
  const c = functions("async function load()", "async function showCode(", {
    busy: { value: false },
    policy: { value: null },
    form: { value: { durationHours: 1 } },
    rooms: { value: [] },
    reservations: { value: [] },
    violations: { value: [] },
    read: async (path) => {
      if (path === "/reservation-policy") throw new Error("temporarily unavailable");
      if (path === "/rooms") return { items: [] };
      if (path.startsWith("/reservations?page")) return { items: [{ id: "booking" }] };
      return [];
    },
    Promise,
  });
  await c.load();
  assert.equal(c.policy.value, null);
  assert.deepEqual(c.reservations.value, [{ id: "booking" }]);
  assert.match(source, /<el-form :disabled="!policy"/);
  assert.match(source, /:disabled="busy \|\| !policy" @click="repeat\(row\)"/);
});
test("students cannot fetch room codes; managers can open and collapse one reservation", async () => {
  let requests = 0;
  const c = functions("async function showCode(", "async function checkIn(", {
    session: { user: { permissions: [] } },
    codeVisible: { value: {} },
    codeLoading: { value: {} },
    codes: { value: {} },
    read: async () => {
      requests++;
      return { code: "012345" };
    },
  });
  const item = { id: "booking", roomId: "room" };
  await c.showCode(item);
  assert.equal(requests, 0);
  c.session.user.permissions = ["resources:manage"];
  await c.showCode(item);
  assert.equal(requests, 1);
  assert.equal(c.codes.value.room, "012345");
  assert.equal(c.codeVisible.value.booking, true);
  await c.showCode(item);
  assert.equal(c.codeVisible.value.booking, false);
  assert.equal(requests, 1);
});
test("resource manager can reveal a room code without a personal reservation", async () => {
  let requested;
  const start = adminSource.indexOf("async function showCode(");
  const end = adminSource.indexOf("onMounted(load)", start);
  const c = {};
  vm.createContext(c);
  vm.runInContext(
    ts.transpile(adminSource.slice(start, end), {
      target: ts.ScriptTarget.ES2022,
    }),
    Object.assign(c, {
      codeVisible: { value: {} },
      codeLoading: { value: {} },
      codes: { value: {} },
      read: async (path) => {
        requested = path;
        return { code: "012345" };
      },
    }),
  );
  await c.showCode("room");
  assert.equal(requested, "/rooms/room/check-in-code");
  assert.equal(c.codes.value.room, "012345");
  assert.equal(c.codeVisible.value.room, true);
  assert.match(adminSource, /今日签到码/);
  assert.match(adminSource, /查看签到码/);
  assert.match(appSource, /v-if="session\.user\.permissions\.includes\('resources:manage'\)"/);
  assert.match(source, /session\.user\?\.permissions\.includes\('resources:manage'\)/);
});
test("check-in uses entered onsite code, never the code cached for manager display", async () => {
  let sent,
    loads = 0;
  const c = functions("async function checkIn(", "async function repeat(", {
    ElMessageBox: { prompt: async () => ({ value: "012345" }) },
    codes: { value: { room: "999999" } },
    crypto: { randomUUID: () => "test-key" },
    command: async (path, body) => {
      sent = { path, body };
    },
    load: async () => {
      loads++;
    },
  });
  await c.checkIn({ id: "booking", roomId: "room" });
  assert.equal(sent.body.code, "012345");
  assert.equal(sent.path, "/reservations/booking/check-in");
  assert.equal(loads, 1);
  sent = null;
  c.ElMessageBox.prompt = async () => {
    throw "cancel";
  };
  await c.checkIn({ id: "booking" });
  assert.equal(sent, null);
});
test("repeat reads latest duration limit and does not select an unavailable seat", async () => {
  const c = functions("async function repeat(", "let seatsRequest", {
    read: async () => ({ maxDurationHours: 2, maxAdvanceDays: 10, version: 2 }),
    policy: { value: { maxDurationHours: 4, maxAdvanceDays: 10, version: 1 } },
    form: { value: {} },
    seats: { value: [] },
    nextWholeHour: () => new Date("2026-12-21T00:00:00Z"),
    loadSeats: async () => {},
    Date,
    Math,
  });
  await c.repeat({
    roomId: "r",
    seatId: "s",
    purpose: "review",
    startAt: "2026-12-21T00:00:00Z",
    endAt: "2026-12-21T06:00:00Z",
  });
  assert.equal(c.form.value.durationHours, 2);
  assert.equal(c.form.value.seatId, "");
  assert.equal(c.policy.value.maxAdvanceDays, 10);
});
test("availability reasons distinguish closure, maintenance, booking and unknown states", () => {
  const c = { exports: {} };
  vm.createContext(c);
  const text = readFileSync(
    new URL("../../web/src/domain/availability.ts", import.meta.url),
    "utf8",
  );
  vm.runInContext(ts.transpile(text, { module: ts.ModuleKind.CommonJS }), c);
  const label = c.exports.availabilityLabel;
  assert.equal(label(false, "OUTSIDE_OPEN_HOURS"), "不在开放时段");
  assert.equal(label(false, "MAINTENANCE"), "维修中");
  assert.equal(label(false, "ROOM_APPLICATION"), "整教室占用");
  assert.equal(label(false, "NO_AVAILABLE_SEATS"), "暂无可用座位");
  assert.equal(label(false, undefined), "暂不可用");
  assert.equal(label(false, "NEW_REASON"), "NEW_REASON");
});

test("Compose gateway override covers every API without publishing internal ports", async () => {
  const previous = process.env.CAMPUS_API_PROXY_TARGET;
  process.env.CAMPUS_API_PROXY_TARGET = "http://127.0.0.1:8080";
  try {
    const { config } = await loadConfigFromFile(
      { command: "serve", mode: "test" },
      fileURLToPath(new URL("../../web/vite.config.ts", import.meta.url)),
    );
    for (const target of Object.values(config.server.proxy))
      assert.equal(target, "http://127.0.0.1:8080");
  } finally {
    if (previous === undefined) delete process.env.CAMPUS_API_PROXY_TARGET;
    else process.env.CAMPUS_API_PROXY_TARGET = previous;
  }
});

test("seat lookup ignores an older response after the user changes room", async () => {
  const pending = [];
  const c = functions("let seatsRequest", "async function submit()", {
    form: {
      value: {
        roomId: "old",
        seatId: "",
        startAt: new Date("2026-12-21T00:00:00Z"),
      },
    },
    seats: { value: [] },
    checking: { value: false },
    endAt: { value: new Date("2026-12-21T01:00:00Z") },
    iso: (value) => value.toISOString(),
    encodeURIComponent,
    read: () => new Promise((resolve) => pending.push(resolve)),
  });
  const old = c.loadSeats();
  c.form.value.roomId = "new";
  const latest = c.loadSeats();
  pending[1]([{ id: "new-seat", available: true }]);
  await latest;
  pending[0]([{ id: "old-seat", available: true }]);
  await old;
  assert.equal(c.seats.value[0].id, "new-seat");
  assert.equal(c.checking.value, false);
});

test("submission follows current policy, real whole hours and current seat availability", () => {
  const start = new Date(Math.ceil((Date.now() + 3600000) / 3600000) * 3600000);
  const c = functions("const endAt =", "const labels:", {
    form: {
      value: {
        startAt: start,
        durationHours: 6,
        roomId: "r",
        seatId: "s",
        purpose: "review",
      },
    },
    policy: { value: { maxDurationHours: 8, maxAdvanceDays: 3 } },
    seats: { value: [{ id: "s", available: true }] },
    computed: (fn) => ({
      get value() {
        return fn();
      },
    }),
    Date,
  });
  const valid = () => vm.runInContext("canSubmit.value", c);
  assert.equal(valid(), true);
  c.policy.value.maxDurationHours = 4;
  assert.equal(valid(), false);
  c.form.value.durationHours = 2;
  assert.equal(valid(), true);
  c.form.value.startAt = new Date(+start + 1000);
  assert.equal(valid(), false);
  c.form.value.startAt = start;
  c.seats.value[0].available = false;
  assert.equal(valid(), false);
  c.seats.value[0].available = true;
  c.policy.value = null;
  assert.equal(valid(), false);
});

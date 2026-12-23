// Always run against the disposable integration environment, including before PR #8.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const password = readFileSync('.env', 'utf8').match(/^DEMO_PASSWORD=(.+)$/m)[1];
const base = 'http://127.0.0.1:8080/api/v1';
async function call(path, status, token, data) {
  const response = await fetch(base + path, {
    method: data ? 'POST' : 'GET',
    headers: { 'Content-Type': 'application/json', ...(token && { Authorization: 'Bearer ' + token }) },
    body: data && JSON.stringify(data), signal: AbortSignal.timeout(12000)
  });
  assert.equal(response.status, status, path);
  const result = await response.json();
  assert.ok(result.requestId);
  return result.data;
}
const {token} = await call('/auth/login', 200, null, {username: 'student', password});
try {
  assert.ok((await call('/rooms', 200, token)).items.length > 0);
  await call('/admin/reservation-statistics', 403, token);
  assert.ok(Array.isArray(await call('/notifications', 200, token)));
} finally {
  await call('/auth/logout', 200, token, {});
}
for (const path of ['/rooms', '/auth/me', '/notifications']) await call(path, 401, token);
console.log('PASS: shared identity, resource and notification access, statistics permissions and logout');

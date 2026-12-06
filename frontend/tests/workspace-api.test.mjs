import assert from 'node:assert/strict';
import test from 'node:test';
import { dateTime, write } from '../src/workspace/api.ts';

test('operational timestamps respect preference and fall back for unsupported browser zones', () => {
  const instant = '2026-11-29T22:15:00Z';
  const options = { dateStyle: 'medium', timeStyle: 'short' };
  assert.equal(dateTime(instant, 'Asia/Kolkata'),
    new Intl.DateTimeFormat(undefined, { ...options, timeZone: 'Asia/Kolkata' }).format(new Date(instant)));
  assert.equal(dateTime(instant, 'Not/AZone'), new Intl.DateTimeFormat(undefined, options).format(new Date(instant)));
});

test('knowledge upload preserves the multipart boundary and sends the CSRF token', async (context) => {
  const requests = [];
  context.mock.method(globalThis, 'fetch', async (url, options) => {
    requests.push({ url, options });
    return new Response(requests.length === 1 ? '{"headerName":"X-CSRF","token":"fixture"}' : '{}');
  });
  const form = new FormData();
  form.set('file', new File(['policy'], 'policy.md'));
  await write('/knowledge/documents/upload', 'POST', form);
  assert.equal(requests[1].options.headers['X-CSRF'], 'fixture');
  assert.equal(requests[1].options.headers['Content-Type'], undefined);
  assert.equal(requests[1].options.body, form);
});

test('knowledge deletion authenticates with CSRF and sends no body', async (context) => {
  const fetch = context.mock.method(globalThis, 'fetch', async (url) =>
    url.endsWith('/csrf') ? new Response('{"headerName":"X-CSRF","token":"fixture"}') :
      new Response(null, {status:204}));
  await write('/knowledge/documents/id','DELETE');
  const options = fetch.mock.calls[1].arguments[1];
  assert.equal(options.method, 'DELETE');
  assert.equal(options.headers['X-CSRF'], 'fixture');
  assert.equal(options.body, undefined);
});

test('approval decision carries the reviewed version and CSRF token', async (context) => {
  const fetch = context.mock.method(globalThis, 'fetch', async url =>
    url.endsWith('/csrf') ? new Response('{"headerName":"X-CSRF","token":"fixture"}') : new Response('{}'));
  const decision = { decision: 'APPROVE', version: 3, revision: 2, comment: 'Reviewed' };
  await write('/orgs/tenant/approvals/id/decisions', 'POST', decision);
  const [url, options] = fetch.mock.calls[1].arguments;
  assert.equal(url, '/api/v1/orgs/tenant/approvals/id/decisions');
  assert.equal(options.headers['X-CSRF'], 'fixture');
  assert.deepEqual(JSON.parse(options.body), decision);
});

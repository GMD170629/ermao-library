import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { once } from 'node:events';
import { copyFile, lstat, mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import http from 'node:http';
import net from 'node:net';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { fileURLToPath, pathToFileURL } from 'node:url';

const packaged = process.env.FNOS_TEMPLATE_DIR;
const app = packaged ? join(packaged, 'app') : fileURLToPath(new URL('../deploy/fnos/app', import.meta.url));
const { startFnGateway } = await import(packaged
  ? pathToFileURL(join(app, 'docker/fnos-gateway.mjs'))
  : './fnos-gateway.mjs');
const prefix = '/app/ermao-books';

async function fixture(t) {
  const target = await mkdtemp(join(tmpdir(), 'ermao-fnos-'));
  t.after(() => rm(target, { recursive: true, force: true }));
  await mkdir(join(target, 'ui'));
  await copyFile(join(app, 'ui/config'), join(target, 'ui/config'));
  return { target, socketPath: join(target, 'app.sock') };
}

async function start(t, web, target) {
  web.listen(0, '127.0.0.1');
  await once(web, 'listening');
  const gateway = await startFnGateway(target, { hostname: '127.0.0.1', port: web.address().port });
  t.after(() => {
    gateway.close();
    web.close();
  });
}

function request(socketPath, path, { headers, body } = {}) {
  return new Promise((resolve, reject) => {
    const req = http.request({ socketPath, path, headers, method: body ? 'POST' : 'GET', agent: false },
      response => {
        const chunks = [];
        response.on('data', chunk => chunks.push(chunk));
        response.on('error', reject);
        response.on('end', () => resolve({
          status: response.statusCode, headers: response.headers, body: Buffer.concat(chunks).toString()
        }));
      });
    req.on('error', reject);
    req.end(body);
  });
}

test('registered socket routes health, native API, and Range requests without prefix collisions', async t => {
  const { target, socketPath } = await fixture(t);
  const paths = [];
  const web = http.createServer((req, res) => {
    paths.push(req.url);
    if (req.headers.range) {
      res.writeHead(206, { 'Content-Range': 'bytes 1-3/5' });
      res.end('bcd');
    } else res.end(req.url);
  });
  await start(t, web, target);
  assert.ok((await lstat(socketPath)).isSocket());
  assert.equal((await request(socketPath, prefix)).body, '/api/health');
  assert.equal((await request(socketPath, prefix + '/api/health')).body, '/api/health');
  const path = '/api/mobile/compatibility?device=a%2Fb&key=1&key=2';
  assert.equal((await request(socketPath, prefix + path)).body, path);
  const chunk = await request(socketPath, prefix + '/api/books/1/content', {headers: {Range: 'bytes=1-3'}});
  assert.equal(chunk.status, 206);
  assert.equal(chunk.body, 'bcd');
  assert.equal(chunk.headers['content-range'], 'bytes 1-3/5');
  for (const other of ['/api/health', prefix + '-other/api/health']) {
    assert.equal((await request(socketPath, other)).status, 404);
  }
  assert.equal(paths.length, 4);
});

test('keeps fnOS identity separate from Ermao sessions and scopes refresh/logout cookies', async t => {
  const { target, socketPath } = await fixture(t);
  const seen = [];
  const web = http.createServer(async (req, res) => {
    let body = '';
    for await (const chunk of req) body += chunk;
    seen.push({ headers: req.headers, body, method: req.method });
    res.setHeader('Set-Cookie', ['shuku_session=sample; Path=/; HttpOnly; SameSite=lax',
      'shuku_session=; Max-Age=0; path=/; HttpOnly']);
    res.writeHead(307, { Location: '/api/auth/me' });
    res.end();
  });
  await start(t, web, target);
  const headers = {
    host: 'nas.example.test', 'X-Forwarded-Proto': 'https',
    'X-Trim-Userid': '123', 'X-Trim-Username': 'sample', 'X-Trim-Isadmin': 'true',
    cookie: 'nas=private; shuku_session=abc; shuku_locale=zh-CN; another=other'
  };
  const result = await request(socketPath, prefix + '/api/auth/login', { headers, body: '{"example":true}' });
  assert.equal(seen[0].method, 'POST');
  assert.equal(seen[0].body, '{"example":true}');
  assert.equal(seen[0].headers.host, headers.host);
  assert.equal(seen[0].headers.cookie, 'shuku_session=abc; shuku_locale=zh-CN');
  assert.equal(Object.keys(seen[0].headers).some(k => k.startsWith('x-trim-')), false);
  assert.equal(result.headers.location, prefix + '/api/auth/me');
  assert.deepEqual(result.headers['set-cookie'], [
    'shuku_session=sample; HttpOnly; SameSite=lax; Path=' + prefix + '; Secure',
    'shuku_session=; Max-Age=0; HttpOnly; Path=' + prefix + '; Secure'
  ]);
  await request(socketPath, prefix + '/api/health', { headers: { cookie: 'nas=private' } });
  assert.equal(seen[1].headers.cookie, undefined);
});

test('passes the prefixed WebSocket handshake through the same transport', {timeout: 5000}, async t => {
  const { target, socketPath } = await fixture(t);
  const web = http.createServer();
  web.on('upgrade', (req, socket) => {
    assert.equal(req.url, '/api/events?stream=1');
    assert.equal(req.headers.cookie, 'shuku_session=abc');
    socket.end('HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n\r\n');
  });
  await start(t, web, target);
  const client = net.connect(socketPath);
  t.after(() => client.destroy());
  client.write('GET ' + prefix + '/api/events?stream=1 HTTP/1.1\r\nHost: nas.example.test\r\n'
    + 'Connection: Upgrade\r\nUpgrade: websocket\r\nCookie: nas=private; shuku_session=abc\r\n\r\n');
  const [data] = await once(client, 'data');
  assert.match(data.toString(), /^HTTP\/1\.1 101/);
});

test('restart recovers only orphaned sockets and preserves files and live listeners', async t => {
  const { target, socketPath } = await fixture(t);
  await writeFile(socketPath, 'keep');
  await assert.rejects(startFnGateway(target), /Expected a Unix socket/);
  assert.equal(await readFile(socketPath, 'utf8'), 'keep');
  await rm(socketPath);
  execFileSync('python3', ['-c', 'import socket,sys; socket.socket(socket.AF_UNIX).bind(sys.argv[1])', socketPath]);
  await start(t, http.createServer((req, res) => res.end('ok')), target);
  await assert.rejects(startFnGateway(target), /already serving/);
  assert.equal((await request(socketPath, prefix + '/api/health')).body, 'ok');
});

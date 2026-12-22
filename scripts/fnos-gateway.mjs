// Installed by build-fnos-package.sh in target/docker, alongside the shared proxy.
import { spawn } from 'node:child_process';
import { createHash, createHmac, randomBytes } from 'node:crypto';
import { once } from 'node:events';
import { lstat, readFile, unlink } from 'node:fs/promises';
import net from 'node:net';
import { join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { createProxyServer } from './unified-http-gateway.mjs';

function scopeHeaders(headers, prefix, secure) {
  if (headers['set-cookie']) {
    headers['set-cookie'] = headers['set-cookie'].map(cookie => {
      // Apply the same Path on login, refresh and logout. The port keeps its own Path=/.
      const scoped = cookie.replace(/;\s*path=[^;]*/gi, '') + '; Path=' + prefix;
      return secure && !/;\s*secure(?:;|$)/i.test(scoped) ? scoped + '; Secure' : scoped;
    });
  }
  if (/^\/(?!\/)/.test(headers.location ?? '')) headers.location = prefix + headers.location;
  return headers;
}

// Node does not expose SO_PEERCRED. Pass a duplicate of the accepted fd to
// Python, already part of the application image. No credentials in argv.
const peerUids = new WeakMap();
function peerUid(socket) {
  if (!peerUids.has(socket)) {
    const child = spawn('python3', ['-I', '-S', '-c',
      'import socket,struct; s=socket.socket(fileno=3); print(struct.unpack("iII",s.getsockopt(socket.SOL_SOCKET,socket.SO_PEERCRED,12))[1])'
    ], { stdio: ['ignore', 'pipe', 'inherit', socket] });
    let result = '';
    child.stdout.setEncoding('utf8').on('data', chunk => { result += chunk; });
    const check = once(child, 'close').then(([code]) => {
      if (code !== 0 || !/^\d+$/.test(result.trim())) throw new Error('Cannot verify fnOS socket peer');
      return result.trim();
    });
    peerUids.set(socket, check);
  }
  return peerUids.get(socket);
}

async function loadInstallation(directory) {
  if (!directory) return null;
  const key = await readFile(join(directory, 'gateway.key'));
  const peers = (await readFile(join(directory, 'peers'), 'ascii')).trim().split(',');
  if (key.length !== 32 || !peers.every(uid => /^\d+$/.test(uid))) throw new Error('Invalid fnOS installation');
  return { key, peers: new Set(peers) };
}

async function authenticate(request, target, installation, uid, name, sessions) {
  if (!installation.peers.has(await peerUid(request.socket))) return target;
  const username = Buffer.from(name, 'latin1').toString('base64url');
  const session = sessions[0]?.slice('shuku_session='.length);
  const hash = session ? createHash('sha256').update(session).digest('hex') : '';
  const message = ['v1', Date.now(), randomBytes(16).toString('hex'), uid, username].join('.');
  const signature = createHmac('sha256', installation.key)
    .update([request.method, target.path, hash, message].join('\n')).digest('hex');
  request.headers['x-ermao-fnos'] = message + '.' + signature;
  return target;
}

function route(request, prefix, upstream, installation) {
  const url = request.url ?? '';
  const end = url.indexOf('?');
  const pathname = end < 0 ? url : url.slice(0, end);
  if (pathname !== prefix && !pathname.startsWith(prefix + '/')) return null;
  const relative = pathname.slice(prefix.length);
  const path = (relative === '' || relative === '/' ? '/api/health' : relative)
    + (end < 0 ? '' : url.slice(end));

  // Never forward NAS cookies, user-supplied proofs or raw platform identity.
  const headers = request.headers;
  const uid = headers['x-trim-userid'];
  const name = headers['x-trim-username'];
  const cookies = (headers.cookie ?? '').split(';').map(value => value.trim())
    .filter(value => /^(?:shuku_session|shuku_locale)=/.test(value));
  if (cookies.length) headers.cookie = cookies.join('; ');
  else delete headers.cookie;
  for (const name of Object.keys(headers)) {
    if (/^(?:x-trim-|x-ermao-fnos$)/.test(name.replaceAll('_', '-'))) delete headers[name];
  }
  const secure = headers['x-forwarded-proto'] === 'https';
  const target = { ...upstream, path, responseHeaders: values => scopeHeaders(values, prefix, secure) };
  const sessions = cookies.filter(value => value.startsWith('shuku_session='));
  if (installation && !request.upgrade && !headers.upgrade && sessions.length <= 1 &&
      /^(?:GET \/api\/auth\/fnos\/status|POST \/api\/auth\/fnos\/(?:login|bind))$/.test(request.method + ' ' + path) &&
      /^\d+$/.test(uid ?? '') && name && request.headersDistinct['x-trim-username']?.length === 1) {
    return authenticate(request, target, installation, uid, name, sessions);
  }
  return target;
}

// A crash can leave a socket inode on the persistent target mount. Never
// unlink a live listener or a regular file occupying the configured name.
async function removeStaleSocket(path) {
  let entry;
  try {
    entry = await lstat(path);
  } catch (error) {
    if (error.code === 'ENOENT') return;
    throw error;
  }
  if (!entry.isSocket()) throw new Error('Expected a Unix socket at ' + path);
  const probe = net.connect(path);
  try {
    await once(probe, 'connect');
    throw new Error('Gateway socket is already serving');
  } catch (error) {
    if (error.code !== 'ECONNREFUSED') throw error;
    const current = await lstat(path);
    if (!current.isSocket() || current.ino !== entry.ino || current.dev !== entry.dev) throw error;
    await unlink(path);
  } finally {
    probe.destroy();
  }
}

export async function startFnGateway(appDir, upstream,
  identityDir = process.env.FNOS_IDENTITY_DIR) {
  const config = JSON.parse(await readFile(join(appDir, 'ui/config'), 'utf8'));
  const { gatewayPrefix, gatewaySocket } = Object.values(config['.url']).find(entry => entry.gatewaySocket);
  const socketPath = join(appDir, gatewaySocket);
  await removeStaleSocket(socketPath);
  const installation = await loadInstallation(identityDir);
  const server = createProxyServer(request => route(request, gatewayPrefix, upstream, installation));
  // The fnOS proxy and package run as different users.
  server.listen({ path: socketPath, readableAll: true, writableAll: true });
  await once(server, 'listening');
  return server;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const hostname = process.env.FNOS_WEB_HOST;
  if (!hostname) throw new Error('Missing fnOS Web service hostname');
  const server = await startFnGateway(fileURLToPath(new URL('../', import.meta.url)), { hostname, port: 3000 });
  for (const signal of ['SIGTERM', 'SIGINT']) process.once(signal, () => server.close());
}

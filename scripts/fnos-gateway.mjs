// Installed by build-fnos-package.sh in target/docker, alongside the shared proxy.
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

function route(request, prefix, upstream) {
  const url = request.url ?? '';
  const end = url.indexOf('?');
  const pathname = end < 0 ? url : url.slice(0, end);
  if (pathname !== prefix && !pathname.startsWith(prefix + '/')) return null;
  const relative = pathname.slice(prefix.length);
  const path = (relative === '' || relative === '/' ? '/api/health' : relative)
    + (end < 0 ? '' : url.slice(end));

  // fnOS has already checked the NAS session. Only the application's cookies
  // belong at the normal web port. No identity assertion is trusted there.
  const headers = request.headers;
  const cookies = (headers.cookie ?? '').split(';').map(value => value.trim())
    .filter(value => /^(?:shuku_session|shuku_locale)=/.test(value));
  if (cookies.length) headers.cookie = cookies.join('; ');
  else delete headers.cookie;
  for (const name of Object.keys(headers)) {
    if (name.startsWith('x-trim-')) delete headers[name];
  }
  const secure = headers['x-forwarded-proto'] === 'https';
  return { ...upstream, path, responseHeaders: values => scopeHeaders(values, prefix, secure) };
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

export async function startFnGateway(appDir, upstream = { hostname: 'web', port: 3000 }) {
  const config = JSON.parse(await readFile(join(appDir, 'ui/config'), 'utf8'));
  const { gatewayPrefix, gatewaySocket } = config['.url']['ermao-books.gateway'];
  const socketPath = join(appDir, gatewaySocket);
  await removeStaleSocket(socketPath);
  const server = createProxyServer(request => route(request, gatewayPrefix, upstream));
  // The fnOS proxy and package run as different users.
  server.listen({ path: socketPath, readableAll: true, writableAll: true });
  await once(server, 'listening');
  return server;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const server = await startFnGateway(fileURLToPath(new URL('../', import.meta.url)));
  for (const signal of ['SIGTERM', 'SIGINT']) process.once(signal, () => server.close());
}

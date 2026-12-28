import { X509Certificate } from 'node:crypto';
import { isIP } from 'node:net';
import https from 'node:https';
import { readFile } from 'node:fs/promises';

// An optional extra listener for the same server and data root, never a second sync database.
export async function listenDirectTls(backend, configuration) {
  if (!configuration) return null;
  if (!Number.isInteger(configuration.port) || configuration.port < 1 || configuration.port > 65535)
    throw new Error('Invalid additional HTTPS listener port');
  const server = https.createServer({
    key: await readFile(configuration.keyFile), cert: await readFile(configuration.certificateFile), minVersion: 'TLSv1.2',
  }, (request, response) => backend.emit('request', request, response));
  // IP clients keep their pinned leaf. Only this exact DNS name selects the extra identity.
  const named = configuration.namedCertificate;
  if (named) {
    const { hostname } = named;
    const cert = await readFile(named.certificateFile);
    const leaf = new X509Certificate(cert);
    if (typeof hostname !== 'string' || hostname.length > 253 ||
        isIP(hostname) || !hostname.split('.').every(label => /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/i.test(label)) ||
        !leaf.checkHost(hostname, { subject: 'never', wildcards: false })) {
      throw new Error('Invalid named TLS certificate or DNS name');
    }
    server.addContext(hostname, { key: await readFile(named.keyFile), cert, minVersion: 'TLSv1.2' });
  }
  server.requestTimeout = 10 * 60 * 1000;
  server.headersTimeout = 30000;
  server.on('connection', socket => socket.setKeepAlive(true, 30000));
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(configuration.port, configuration.host ?? '0.0.0.0', resolve);
  });
  return server;
}

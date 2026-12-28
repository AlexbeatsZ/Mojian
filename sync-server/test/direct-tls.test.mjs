import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { X509Certificate } from 'node:crypto';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import { createServer } from 'node:http';
import https from 'node:https';
import { once } from 'node:events';
import { tmpdir } from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { listenDirectTls } from '../direct-tls.mjs';

test('named TLS identity shares the handler and leaves IP pins unchanged', async t => {
  const dir = await mkdtemp(path.join(tmpdir(), 'mojian-tls-'));
  t.after(() => rm(dir, { recursive: true, force: true }));
  function issue(name, san) {
    const keyFile = path.join(dir, name + '.key'), certificateFile = path.join(dir, name + '.crt');
    execFileSync('openssl', ['req', '-newkey', 'rsa:2048', '-x509', '-nodes', '-days', '1',
      '-subj', '/CN=' + name, '-addext', 'subjectAltName=' + san, '-keyout', keyFile, '-out', certificateFile],
    { stdio: 'ignore' });
    return { keyFile, certificateFile };
  }
  const hostname = 'sync.example.test';
  const backend = createServer((req, res) => res.end('same backend'));
  backend.listen(0, '127.0.0.1');
  await once(backend, 'listening');
  const port = backend.address().port;
  await new Promise(resolve => backend.close(resolve));
  const config = { host: '127.0.0.1', port, ...issue('default', 'IP:127.0.0.1'),
    namedCertificate: { hostname, ...issue('named', 'DNS:' + hostname) } };
  await assert.rejects(listenDirectTls(backend, { ...config,
    namedCertificate: { ...config.namedCertificate, hostname: 'wrong.example.test' } }), /Invalid named/);
  const server = await listenDirectTls(backend, config);
  t.after(() => server.close());
  for (const servername of [hostname, '', hostname]) {
    const ca = await readFile((servername ? config.namedCertificate : config).certificateFile);
    const req = https.get({ host: config.host, port, servername, ca, agent: false });
    const [res] = await once(req, 'response');
    assert.equal(res.socket.getPeerCertificate().fingerprint256, new X509Certificate(ca).fingerprint256);
    let body = '';
    for await (const chunk of res) body += chunk;
    assert.equal(body, 'same backend');
  }
});

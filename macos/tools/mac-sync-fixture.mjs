// Isolated HTTP contract exercised by Swift XCTest. Port and data root are test-owned.
import { createSyncServer } from '../../sync-server/server.mjs';
import { createHash, randomUUID } from 'node:crypto';
import { once } from 'node:events';
import { createInterface } from 'node:readline';

const token = 'isolated-mojian-macos-sync-fixture-token';
const service = await createSyncServer({ root: process.argv[2], token });
service.server.listen(0, '127.0.0.1');
await once(service.server, 'listening');
const endpoint = 'http://127.0.0.1:' + service.server.address().port + '/mojian-sync/v1/';
const requests = [];
service.server.on('request', request => requests.push([request.method, request.url]));
const headers = { Authorization: 'Bearer ' + token };
const call = async (path, method = 'GET', body) => {
  const response = await fetch(endpoint + path, { method, headers, body });
  if (!response.ok) throw new Error('Fixture ' + method + ' ' + path + ': ' + response.status);
  return response;
};
const manifest = async () => (await call('manifest')).json();
const directory = Symbol('directory');
const folder = '测试本';
const descriptor = folder + '/.mojian-folder.json';
const page = folder + '/页面.mojian';
const index = JSON.stringify({ version: 3, id: 'fixture-folder', sortKey: 'a0' });
const makePage = (text, id = 'fixture-page') => JSON.stringify({ version: 3, id, sortKey: 'a0',
  page: { title: '页面' }, content: { version: 2, revision: 1, text, strokes: [] } });

async function update(changes) {
  const state = await manifest();
  const operations = [];
  for (const [path, content] of Object.entries(changes)) {
    const folderItem = content === directory;
    const hash = content === null || folderItem ? null : createHash('sha256').update(content).digest('hex');
    if (hash) await call('blobs/' + hash, 'PUT', content);
    operations.push({ path, hash, ...(folderItem ? { directory: true } : {}), expectedVersion: state.files[path]?.version ?? 0 });
  }
  return (await call('commit', 'POST', JSON.stringify({
    workspaceId: state.workspaceId, deviceId: 'mac-fixture-remote-device', operationId: randomUUID(), changes: operations,
  }))).json();
}

const seeded = await update({ [folder]: directory, [descriptor]: index, [page]: makePage('initial') });
requests.length = 0;
console.log(JSON.stringify({ endpoint, token, workspaceId: seeded.workspaceId, enabled: true }));

const lines = createInterface({ input: process.stdin });
for await (const line of lines) {
  const command = JSON.parse(line);
  try {
    switch (command.action) {
      case 'update': await update({ [page]: makePage(command.text) }); console.log('true'); break;
      case 'add-independent': await update({ [folder + '/远端独立.mojian']: makePage(command.text, 'fixture-remote-independent') }); console.log('true'); break;
      case 'atomic-pages':
        await update({ [page]: makePage('together'), [folder + '/远端独立.mojian']: makePage('together', 'fixture-remote-independent') });
        console.log('true'); break;
      case 'delete-page': await update({ [page]: null }); console.log('true'); break;
      case 'delete-library': await update({ [page]: null, [descriptor]: null, [folder]: null }); console.log('true'); break;
      case 'manifest': console.log(JSON.stringify(await manifest())); break;
      case 'requests': console.log(JSON.stringify(requests)); break;
      case 'close': break;
      default: throw new Error('Unknown fixture command');
    }
  } catch (error) {
    console.log(JSON.stringify({ fixtureError: String(error) }));
  }
  if (command.action === 'close') break;
}
await service.close();
console.log('true');

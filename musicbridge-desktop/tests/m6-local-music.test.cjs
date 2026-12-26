const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {
  sanitizeFileSegment,
  buildSafeRelativePath,
  validateDownloadDirectory,
  resolveSafeTargetPath,
  inspectDownloadedFile,
  checkLocalRecord
} = require('../dist-electron/local-music-policy.js');
const { LocalMusicStore } = require('../dist-electron/local-music-store.js');
const { LocalMusicService } = require('../dist-electron/local-music.js');
const { readLocalAudioMetadata, sanitizeText, fallbackTitleFromPath } = require('../dist-electron/audio-metadata.js');

function tempDir(prefix) {
  return fs.mkdtempSync(path.join(os.tmpdir(), prefix));
}

function writeFakeMp3(filePath, size = 64) {
  const bytes = Buffer.alloc(size, 0);
  bytes.write('ID3', 0, 'latin1');
  fs.writeFileSync(filePath, bytes);
}

test('M6 文件名消毒：非法字符、空值、保留名、长度与路径穿越', () => {
  assert.equal(sanitizeFileSegment('A/B\\C:D*E?"F<G>|H', 'fallback'), 'A_B_C_D_E__F_G__H');
  assert.equal(sanitizeFileSegment('', 'Unknown Title'), 'Unknown Title');
  assert.equal(sanitizeFileSegment('  ..  ', 'fallback'), 'fallback');
  assert.equal(sanitizeFileSegment('CON', 'fallback'), '_CON');
  assert.equal(sanitizeFileSegment('a.b...', 'fallback'), 'a.b');
  assert.equal(Array.from(sanitizeFileSegment('长'.repeat(100), 'x', 20)).length, 20);
  assert.equal(buildSafeRelativePath('', '', 'mp3'), 'Unknown Artist/Unknown Title.mp3');
  assert.throws(() => buildSafeRelativePath('a', 'b', 'exe'));
});

test('M6 保存目录与目标路径安全校验：拒绝相对路径/根目录/越界，同名不覆盖', () => {
  const root = tempDir('mb-music-policy-');
  assert.throws(() => validateDownloadDirectory('relative/path'));
  assert.throws(() => validateDownloadDirectory('/'));
  assert.throws(() => validateDownloadDirectory('/tmp/bad\u0000path'));
  assert.throws(() => validateDownloadDirectory(''));
  assert.equal(validateDownloadDirectory(root), root);

  const first = resolveSafeTargetPath(root, '晴天', ['周杰伦'], 'MP3', () => false);
  assert.equal(first.targetPath, path.join(root, '周杰伦', '晴天.mp3'));
  assert.equal(first.directoryPath, path.join(root, '周杰伦'));

  const second = resolveSafeTargetPath(root, '晴天', ['周杰伦'], 'MP3',
    (candidate) => candidate === first.targetPath);
  assert.equal(second.targetPath, path.join(root, '周杰伦', '晴天 (2).mp3'));

  const traversal = resolveSafeTargetPath(root, '../../etc/passwd', ['../root'], 'FLAC', () => false);
  assert.equal(traversal.targetPath.startsWith(root + path.sep), true);
  assert.equal(traversal.targetPath.includes(`${path.sep}etc${path.sep}`), false);
  assert.equal(path.relative(root, traversal.targetPath).startsWith('..'), false);
});

test('M6 文件完整性校验：有效音频通过，HTML/格式不符/大小不符/空文件拒绝', () => {
  const dir = tempDir('mb-music-integrity-');
  const good = path.join(dir, 'good.mp3');
  writeFakeMp3(good, 128);
  const ok = inspectDownloadedFile(good, { expectedFormat: 'MP3', expectedSizeBytes: 128 });
  assert.equal(ok.valid, true);
  assert.equal(ok.format, 'MP3');
  assert.equal(ok.sizeBytes, 128);

  const mismatchFormat = inspectDownloadedFile(good, { expectedFormat: 'FLAC' });
  assert.equal(mismatchFormat.valid, false);
  assert.match(mismatchFormat.reasons.join(';'), /格式与期望不一致/);

  const mismatchSize = inspectDownloadedFile(good, { expectedSizeBytes: 999 });
  assert.equal(mismatchSize.valid, false);

  const html = path.join(dir, 'error.mp3');
  fs.writeFileSync(html, '<!DOCTYPE html><html>not found</html>');
  const htmlResult = inspectDownloadedFile(html, { expectedFormat: 'MP3' });
  assert.equal(htmlResult.valid, false);
  assert.match(htmlResult.reasons.join(';'), /HTML/);

  const empty = path.join(dir, 'empty.mp3');
  fs.writeFileSync(empty, '');
  assert.equal(inspectDownloadedFile(empty, { expectedFormat: 'MP3' }).valid, false);

  const missing = path.join(dir, 'missing.mp3');
  assert.equal(inspectDownloadedFile(missing, { expectedFormat: 'MP3' }).valid, false);
});

test('M6 本地音乐索引：保存目录与文件关联持久化，重启后恢复', () => {
  const userData = tempDir('mb-music-store-');
  const musicDir = tempDir('mb-music-dir-');
  const store = new LocalMusicStore(userData);
  assert.equal(store.getDownloadDirectory(), null);
  assert.equal(store.setDownloadDirectory(musicDir), musicDir);
  const record = {
    id: 'file-1',
    recordingId: '22222222-2222-4222-8222-222222222222',
    title: '晴天',
    artists: ['周杰伦'],
    fileName: '晴天.mp3',
    filePath: path.join(musicDir, '周杰伦', '晴天.mp3'),
    format: 'MP3',
    sizeBytes: 128,
    durationMs: null,
    sourceProvider: 'archiveorg',
    license: 'CC BY 4.0',
    licenseUrl: 'https://creativecommons.org/licenses/by/4.0/',
    pageUrl: 'https://archive.org/details/item-1',
    taskId: '33333333-3333-4333-8333-333333333333',
    addedAt: new Date().toISOString(),
    managed: true
  };
  store.addFile(record);
  assert.equal(store.addFile(record).id, 'file-1');

  const restarted = new LocalMusicStore(userData);
  assert.equal(restarted.getDownloadDirectory(), musicDir, '重启后应恢复保存目录');
  assert.equal(restarted.listFiles().length, 1, '重启后应恢复本地文件关联');
  assert.equal(restarted.listFiles('22222222-2222-4222-8222-222222222222')[0].fileName, '晴天.mp3');
  assert.equal(restarted.getFilePath().startsWith(userData), true);
});

test('M6 本地文件管理：关联已有文件、缺失检测、移除关联与删除文件明确区分', () => {
  const userData = tempDir('mb-music-user-');
  const sourceDir = tempDir('mb-music-source-');
  const musicDir = tempDir('mb-music-managed-');
  const store = new LocalMusicStore(userData);
  const service = new LocalMusicService(store, musicDir, () => {});

  assert.equal(service.getSettings().downloadDirectory, musicDir);
  const updated = service.updateDirectory(path.join(userData, 'custom-music'));
  assert.equal(updated.ok, true);
  assert.equal(new LocalMusicService(store, musicDir, () => {}).getSettings().downloadDirectory,
    path.join(userData, 'custom-music'));
  assert.equal(service.updateDirectory('relative/path').ok, false);

  const filePath = path.join(sourceDir, '已有歌曲.mp3');
  writeFakeMp3(filePath, 256);
  const linked = service.registerExistingFile(
    '22222222-2222-4222-8222-222222222222', '已有歌曲', ['周杰伦'], filePath
  );
  assert.equal(linked.ok, true);
  assert.equal(linked.file.managed, false);
  assert.equal(linked.file.sourceProvider, 'LOCAL_FILE');
  assert.equal(linked.file.status, 'OK');
  assert.equal(fs.existsSync(filePath), true, '关联已有文件不得移动或修改原文件');
  const duplicate = service.registerExistingFile(
    '22222222-2222-4222-8222-222222222222', '已有歌曲', ['周杰伦'], filePath
  );
  assert.equal(duplicate.file.id, linked.file.id);

  const badFile = path.join(sourceDir, 'bad.mp3');
  fs.writeFileSync(badFile, '<html>error</html>');
  assert.equal(service.registerExistingFile(
    '22222222-2222-4222-8222-222222222222', 'bad', [], badFile
  ).ok, false);

  // 移除关联但保留文件
  const removedLink = service.removeFile(linked.file.id, false);
  assert.equal(removedLink.ok, true);
  assert.equal(removedLink.deletedFile, false);
  assert.equal(fs.existsSync(filePath), true);
  assert.equal(service.listFiles().files.length, 0);

  // 再次关联后删除实际文件
  const second = service.registerExistingFile(
    '22222222-2222-4222-8222-222222222222', '已有歌曲', ['周杰伦'], filePath
  );
  const deleted = service.removeFile(second.file.id, true);
  assert.equal(deleted.ok, true);
  assert.equal(deleted.deletedFile, true);
  assert.equal(fs.existsSync(filePath), false);

  // 文件丢失检测：先写文件并关联，再模拟用户删除
  const lostPath = path.join(sourceDir, 'lost.flac');
  fs.writeFileSync(lostPath, Buffer.concat([Buffer.from('fLaC', 'latin1'), Buffer.alloc(60)]));
  const lost = service.registerExistingFile(
    '22222222-2222-4222-8222-222222222222', '丢失歌曲', [], lostPath
  );
  assert.equal(lost.ok, true);
  fs.unlinkSync(lostPath);
  const checked = service.listFiles('22222222-2222-4222-8222-222222222222');
  assert.equal(checked.files[0].status, 'MISSING');
  assert.equal(checked.files[0].exists, false);
  assert.equal(checkLocalRecord(store.listFiles()[0]).status, 'MISSING');
});

test('M6 Renderer 边界：preload 不暴露通用文件系统能力，仅提供受控本地音乐 IPC', () => {
  const preload = fs.readFileSync(path.join(__dirname, '..', 'electron', 'preload.ts'), 'utf-8');
  assert.equal(preload.includes("from 'node:fs'"), false);
  assert.equal(preload.includes("require('fs')"), false);
  assert.equal(preload.includes('readFileSync'), false);
  assert.equal(preload.includes('writeFileSync'), false);
  assert.match(preload, /listLocalFiles/);
  assert.match(preload, /removeLocalFile/);
  const main = fs.readFileSync(path.join(__dirname, '..', 'electron', 'main.ts'), 'utf-8');
  assert.match(main, /contextIsolation: true/);
  assert.match(main, /sandbox: true/);
  assert.match(main, /local-music:remove/);
});

function syncsafe(value) {
  return Buffer.from([
    (value >>> 21) & 0x7f,
    (value >>> 14) & 0x7f,
    (value >>> 7) & 0x7f,
    value & 0x7f
  ]);
}

function id3Frame(id, text) {
  const body = Buffer.concat([Buffer.from([3]), Buffer.from(text, 'utf8')]);
  const header = Buffer.alloc(10);
  header.write(id, 0, 'latin1');
  header.writeUInt32BE(body.length, 4);
  return Buffer.concat([header, body]);
}

function writeTaggedMp3(filePath, { title, artist, album }) {
  const frames = Buffer.concat([
    id3Frame('TIT2', title),
    id3Frame('TPE1', artist),
    id3Frame('TALB', album)
  ]);
  const tag = Buffer.concat([
    Buffer.from('ID3', 'latin1'),
    Buffer.from([3, 0, 0]),
    syncsafe(frames.length + 64),
    frames,
    Buffer.alloc(64)
  ]);
  fs.writeFileSync(filePath, Buffer.concat([tag, Buffer.alloc(512, 0)]));
}

test('M6 本地音频元数据：读取标签、清洗控制字符、无标签回退文件名', async () => {
  const dir = tempDir('mb-meta-');
  const tagged = path.join(dir, 'track.mp3');
  writeTaggedMp3(tagged, { title: '夜曲', artist: '周杰伦', album: '十一月的萧邦' });
  const meta = await readLocalAudioMetadata(tagged);
  assert.equal(meta.title, '夜曲');
  assert.deepEqual(meta.artists, ['周杰伦']);
  assert.equal(meta.album, '十一月的萧邦');

  const wav = path.join(dir, '安静.wav');
  const dataSize = 800;
  const wavBytes = Buffer.alloc(44 + dataSize, 0);
  wavBytes.write('RIFF', 0, 'latin1');
  wavBytes.writeUInt32LE(36 + dataSize, 4);
  wavBytes.write('WAVE', 8, 'latin1');
  wavBytes.write('fmt ', 12, 'latin1');
  wavBytes.writeUInt32LE(16, 16);
  wavBytes.writeUInt16LE(1, 20);
  wavBytes.writeUInt16LE(1, 22);
  wavBytes.writeUInt32LE(8000, 24);
  wavBytes.writeUInt32LE(8000, 28);
  wavBytes.writeUInt16LE(1, 32);
  wavBytes.writeUInt16LE(8, 34);
  wavBytes.write('data', 36, 'latin1');
  wavBytes.writeUInt32LE(dataSize, 40);
  fs.writeFileSync(wav, wavBytes);
  const fallback = await readLocalAudioMetadata(wav);
  assert.equal(fallback.title, '安静');
  assert.deepEqual(fallback.artists, []);
  assert.equal(fallback.album, null);

  assert.equal(sanitizeText('  a\n b\u0000c  ', 512), 'a b c');
  assert.equal(sanitizeText('  ', 512), null);
  assert.equal(fallbackTitleFromPath('C:/x/未知歌曲.flac'), '未知歌曲');
});

test('M6 本地音乐导入曲库：标签写入元数据、登记本机路径、同路径去重、失败不落索引', async () => {
  const userData = tempDir('mb-import-user-');
  const sourceDir = tempDir('mb-import-source-');
  const musicDir = tempDir('mb-import-managed-');
  const store = new LocalMusicStore(userData);
  const service = new LocalMusicService(store, musicDir, () => {});

  const filePath = path.join(sourceDir, '夜曲.mp3');
  writeTaggedMp3(filePath, { title: '夜曲', artist: '周杰伦', album: '十一月的萧邦' });
  const before = fs.readFileSync(filePath);
  const recordingId = '55555555-5555-4555-8555-555555555555';
  const calls = [];
  const creator = async (metadata) => {
    calls.push(metadata);
    return { ok: true, recordingId, error: null };
  };

  const imported = await service.registerNewFile(filePath, creator);
  assert.equal(imported.ok, true);
  assert.equal(imported.created, true);
  assert.equal(imported.recordingId, recordingId);
  assert.equal(imported.file.recordingId, recordingId);
  assert.equal(imported.file.title, '夜曲');
  assert.deepEqual(imported.file.artists, ['周杰伦']);
  assert.equal(imported.file.sourceProvider, 'LOCAL_FILE');
  assert.equal(imported.file.managed, false);
  assert.equal(calls.length, 1);
  assert.deepEqual(Object.keys(calls[0]).sort(), ['album', 'artists', 'durationMs', 'title']);
  assert.equal(calls[0].title, '夜曲');
  assert.deepEqual(calls[0].artists, ['周杰伦']);
  assert.equal(calls[0].album, '十一月的萧邦');
  assert.equal(JSON.stringify(calls[0]).includes('filePath'), false);
  assert.equal(fs.readFileSync(filePath).equals(before), true, '导入不得修改原文件');

  // 本机索引持久化：重启后仍能按 recordingId 找到文件，且路径只存在本机配置
  const restarted = new LocalMusicStore(userData);
  const stored = restarted.listFiles(recordingId);
  assert.equal(stored.length, 1);
  assert.equal(stored[0].filePath, filePath);
  const json = fs.readFileSync(restarted.getFilePath(), 'utf-8');
  assert.equal(json.includes(recordingId), true);

  // 同路径再次导入：返回原关联，不重复创建曲库记录
  const againCalls = [];
  const again = await service.registerNewFile(filePath, async (metadata) => {
    againCalls.push(metadata);
    return { ok: true, recordingId: '66666666-6666-4666-8666-666666666666', error: null };
  });
  assert.equal(again.ok, true);
  assert.equal(again.created, false);
  assert.equal(again.recordingId, recordingId);
  assert.equal(againCalls.length, 0);

  // 非音频文件拒绝，不调用曲库写入
  const html = path.join(sourceDir, 'bad.mp3');
  fs.writeFileSync(html, '<html>not audio</html>');
  let called = 0;
  const invalid = await service.registerNewFile(html, async () => {
    called += 1;
    return { ok: true, recordingId: '77777777-7777-4777-8777-777777777777', error: null };
  });
  assert.equal(invalid.ok, false);
  assert.equal(invalid.errorCode, 'LOCAL_FILE_INVALID');
  assert.equal(called, 0);

  // 曲库写入失败：不保存本机索引
  const failPath = path.join(sourceDir, '失败歌曲.mp3');
  writeTaggedMp3(failPath, { title: '失败歌曲', artist: '某艺人', album: '某专辑' });
  const failed = await service.registerNewFile(failPath, async () => ({
    ok: false, recordingId: null, error: '后端不可用'
  }));
  assert.equal(failed.ok, false);
  assert.equal(failed.errorCode, 'LOCAL_IMPORT_FAILED');
  assert.match(failed.error, /后端不可用/);
  assert.equal(store.listFiles().length, 1);

  // 相对路径拒绝
  const relative = await service.registerNewFile('relative/file.mp3', creator);
  assert.equal(relative.ok, false);
});

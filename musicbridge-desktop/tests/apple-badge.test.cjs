const test = require('node:test');
const assert = require('node:assert/strict');
const { createHash } = require('node:crypto');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');

const desktopRoot = join(__dirname, '..');
const badgePath = join(desktopRoot, 'src', 'assets', 'itunes-store-badge-cnsc.svg');
const panelPath = join(desktopRoot, 'src', 'panel', 'PanelApp.tsx');
const cssPath = join(desktopRoot, 'src', 'panel', 'panel.css');

test('Apple 商店徽章使用官方 iOS 17 重设计中的 iTunes Store CNSC Get it on 素材（未修改）', () => {
  // Windows 默认 core.autocrlf=true，检出时会把换行转成 CRLF，字节长度与 sha256 随之改变；
  // 官方素材在上游是 LF，所以这里只在比较前归一化换行，文件本身不改（素材必须保持官方原样）。
  const svg = Buffer.from(readFileSync(badgePath).toString('utf8').replace(/\r\n/g, '\n'), 'utf8');
  const sha256 = createHash('sha256').update(svg).digest('hex');
  // 官方来源：https://marketing.services.apple/itunes-identity-guidelines
  // 官方下载：https://www.apple.com/105/media/us/ipoditunes/itunes/2018/3a5387c5_1ebd_4993_9633_ff7264dc27bf/itunes-store-badges/all.zip
  // 包内路径：CNSC/iTunes_Store_Badge/Get_it_on/SVG/CNSC_iTunes_Store_Get_Badge_RGB_012418.svg
  assert.equal(sha256, '00a79fe03481f3ed131b6e54bebc5b15301efe52f63d949ce4b4648db384d5fa');
  assert.equal(svg.length, 17867);

  const text = svg.toString('utf8');
  assert.equal(text.startsWith('<?xml version="1.0" encoding="utf-8"?>'), true);
  assert.match(text, /width="139\.86px"/);
  assert.match(text, /height="41px"/);
  // 官方说明：灰色边框是徽章素材的一部分，不能省略
  assert.equal(text.includes('fill="#A6A6A6"'), true);
  assert.equal(/<script\b/i.test(text), false);
  assert.equal(/https?:\/\//i.test(text.replace(/xmlns(:[a-z0-9]+)?="[^"]*"/gi, '')), false);
});

test('面板使用官方徽章图片替换自绘按钮，并保留准确商店页入口与 courtesy 标注', () => {
  const source = readFileSync(panelPath, 'utf8');
  assert.match(source, /import itunesStoreBadge from '\.\.\/assets\/itunes-store-badge-cnsc\.svg';/);
  assert.match(source, /className="apple-badge-image"/);
  assert.match(source, /src=\{itunesStoreBadge\}/);
  assert.match(source, /alt="在 iTunes Store 上获取"/);
  assert.match(source, /onClick=\{\(\) => void openStore\(\)\}/);
  assert.match(source, /window\.musicbridge\.openStorePage\(candidateId\)/);
  assert.equal(source.includes('provided courtesy of iTunes'), true);
  // 禁止用 Listen on Apple Music 或旧的 Apple Music 自绘文案替代 iTunes Store 徽章
  assert.equal(/Listen on Apple Music/i.test(source), false);
  assert.equal(/>\s*Apple Music\s*</.test(source), false);
});

test('徽章样式保持官方素材原样且满足最小尺寸/留白', () => {
  const css = readFileSync(cssPath, 'utf8');
  const badgeRule = css.match(/\.apple-badge\s*\{[^}]*\}/);
  const imageRule = css.match(/\.apple-badge-image\s*\{[^}]*\}/);
  assert.ok(badgeRule, '缺少 .apple-badge 样式');
  assert.ok(imageRule, '缺少 .apple-badge-image 样式');
  assert.equal(/opacity\s*:|filter\s*:|transform\s*:|background\s*:\s*#/i.test(badgeRule[0]), false);
  assert.match(imageRule[0], /height:\s*41px/);
  assert.match(imageRule[0], /width:\s*auto/);
  // 徽章高度 41px，最小留白为 4.1px；布局间距与卡片内边距均不小于该值
  assert.match(css, /\.compliance\s*\{[^}]*gap:\s*8px/);
});

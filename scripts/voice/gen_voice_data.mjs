// 生成语音 L0 纠错需要的两份静态资源（离线执行，产物进仓库）：
//   1. assets/yumoai/voice/pinyin.txt       常用汉字 → 去声调拼音（多音字用逗号并列）
//   2. assets/yumoai/voice/lexicon/minecraft.txt  Minecraft 1.21.1 中文名（方块/物品/实体）
// 用法：node scripts/voice/gen_voice_data.mjs --zh <zh_cn.json> --pinyin <pinyin.txt> --out <资源根目录>
// 数据来源见 docs/reports/item375-voice-asr-mvp.md。
import fs from 'node:fs';
import path from 'node:path';

const args = {};
for (let i = 2; i < process.argv.length; i += 2) args[process.argv[i].replace(/^--/, '')] = process.argv[i + 1];
if (!args.zh || !args.pinyin || !args.out) {
  console.error('缺少参数：--zh <zh_cn.json> --pinyin <pinyin.txt> --out <资源根目录>');
  process.exit(1);
}

function toneLess(syllable) {
  return syllable.normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase().replace(/[^a-z]/g, '');
}

// ---- 拼音表 ----
const pyLines = fs.readFileSync(args.pinyin, 'utf8').split(/\r?\n/);
const pyOut = [];
for (const raw of pyLines) {
  const line = raw.trim();
  if (!line || line.startsWith('#')) continue;
  const m = /^U\+([0-9A-Fa-f]+):\s*(.+)$/.exec(line);
  if (!m) continue;
  const cp = parseInt(m[1], 16);
  if (cp < 0x4e00 || cp > 0x9fff) continue;
  const readings = m[2].split('#')[0].split(',').map(s => toneLess(s.trim())).filter(s => s.length > 0);
  const uniq = [...new Set(readings)];
  if (uniq.length === 0) continue;
  pyOut.push({ ch: String.fromCodePoint(cp), readings: uniq });
}
pyOut.sort((a, b) => a.ch.codePointAt(0) - b.ch.codePointAt(0));
const pyText = pyOut.map(e => e.ch + ' ' + e.readings.join(',')).join('\n') + '\n';
fs.mkdirSync(path.join(args.out, 'voice'), { recursive: true });
fs.writeFileSync(path.join(args.out, 'voice', 'pinyin.txt'), pyText, 'utf8');

// ---- Minecraft 词库 ----
const lang = JSON.parse(fs.readFileSync(args.zh, 'utf8'));
const cjkOnly = /^[\u4e00-\u9fff]{2,6}$/;
const names = new Set();
for (const [key, value] of Object.entries(lang)) {
  if (!/^(block|item|entity)\.minecraft\./.test(key)) continue;
  if (typeof value !== 'string') continue;
  const name = value.trim();
  if (!cjkOnly.test(name)) continue;
  if (name.endsWith('刷怪蛋')) continue;
  names.add(name);
}
const sorted = [...names].sort((a, b) => a.length - b.length || (a < b ? -1 : a > b ? 1 : 0));
fs.mkdirSync(path.join(args.out, 'voice', 'lexicon'), { recursive: true });
const header = [
  '# Minecraft 1.21.1 中文方块 / 物品 / 实体名（内置词库，语音识别 L0 纠错用）。',
  '# 来源：minecraft-assets 1.21.1 的 zh_cn.json，由 scripts/voice/gen_voice_data.mjs 生成。',
  '# 每行一个词条；玩家可在 config/yumoai-ai/voice-lexicon/ 里放同名文件整份替换，或放其它 .txt 追加。',
  ''
].
join('\n');
fs.writeFileSync(path.join(args.out, 'voice', 'lexicon', 'minecraft.txt'), header + sorted.join('\n') + '\n', 'utf8');

console.log('pinyin 字数=' + pyOut.length + ' 词库条数=' + sorted.length);
console.log('样例：' + sorted.slice(0, 12).join(' / '));
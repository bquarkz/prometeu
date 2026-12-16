#!/usr/bin/env node
// JSON stdin/stdout adapter: the caller supplies the installed Pixelbolt package root.
import {readFile} from 'node:fs/promises';
import {pathToFileURL} from 'node:url';
import {resolve} from 'node:path';

const keys = 'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789';
const fail = message => { throw new Error(message); };

async function main() {
  const packageRoot = process.argv[2];
  if (!packageRoot) fail('Pass the Pixelbolt 0.23.0 package root as the first argument');
  const manifest = JSON.parse(await readFile(resolve(packageRoot, 'package.json'), 'utf8'));
  if (manifest.name !== 'pixelbolt' || manifest.version !== '0.23.0') fail('Pixelbolt 0.23.0 required');
  const chunks = [];
  for await (const chunk of process.stdin) chunks.push(chunk);
  const input = JSON.parse(Buffer.concat(chunks).toString('utf8'));
  const {bitmap, frames, transparentIndex} = input;
  if (!bitmap || bitmap.schemaVersion !== 1 || !Number.isInteger(bitmap.width) || !Number.isInteger(bitmap.height) ||
      bitmap.width < 1 || bitmap.height < 1 || bitmap.width * bitmap.height > 16777216 ||
      !Array.isArray(bitmap.rgba8888) || bitmap.rgba8888.length < 1 || bitmap.rgba8888.length > keys.length ||
      !bitmap.rgba8888.every(c => typeof c === 'string' && /^[0-9A-F]{8}$/.test(c)) ||
      !Number.isInteger(transparentIndex) || !bitmap.rgba8888[transparentIndex] ||
      (bitmap.rgba8888.some(c => c.endsWith('00')) && !bitmap.rgba8888[transparentIndex].endsWith('00')) ||
      !Array.isArray(bitmap.rows) || bitmap.rows.length !== bitmap.height ||
      !bitmap.rows.every(r => Array.isArray(r) && r.length === bitmap.width && r.every(i => Number.isInteger(i) && i >= 0 && i < bitmap.rgba8888.length)))
    fail('Invalid indexed bitmap or transparent index');
  if (!Array.isArray(frames) || frames.length < 1 || frames.length > 256) fail('Provide 1 to 256 frames');
  for (const [i, frame] of frames.entries()) {
    if (!frame || typeof frame.name !== 'string' || !Number.isInteger(frame.durationMs) || frame.durationMs < 1 ||
        !Array.isArray(frame.ops) || frame.ops.some(op => op.op !== 'grid'))
      fail(`Frame ${i}: a name, positive durationMs and grid-only ops are required`);
  }
  const {renderProject} = await import(pathToFileURL(resolve(packageRoot, 'src/core.js')).href);
  const projectFrames = frames.map(({durationMs, ...frame}) => frame);
  const render = colors => renderProject({version: 1, name: 'studio-image', width: bitmap.width, height: bitmap.height,
    palette: Object.fromEntries(colors.map((c, i) => [keys[i], '#' + c])), frames: projectFrames}).frames;
  const markers = bitmap.rgba8888.map((_, i) => (i + 1).toString(16).padStart(6, '0').toUpperCase() + 'FF');
  const labels = render(markers), visible = render(bitmap.rgba8888);
  if (labels.length !== frames.length || visible.length !== frames.length) fail('Provider returned an unexpected frame count');
  const result = labels.map((frame, frameIndex) => {
    const rows = [];
    for (let y = 0; y < bitmap.height; y++) {
      const row = [];
      for (let x = 0; x < bitmap.width; x++) {
        const offset = (y * bitmap.width + x) * 4;
        const color = data => Buffer.from(data.subarray(offset, offset + 4)).toString('hex').toUpperCase();
        const marker = color(frame.data), actual = color(visible[frameIndex].data);
        const index = marker === '00000000' ? transparentIndex : markers.indexOf(marker);
        if (index < 0) fail(`Frame ${frameIndex} at (${x}, ${y}): provider produced an unknown index marker`);
        const expected = bitmap.rgba8888[index];
        if (expected.endsWith('00') ? !actual.endsWith('00') : actual !== expected)
          fail(`Frame ${frameIndex} at (${x}, ${y}): provider result is incompatible with the indexed palette`);
        row.push(index);
      }
      rows.push(row);
    }
    return {durationMs: frames[frameIndex].durationMs, bitmap: {...bitmap, rows}};
  });
  process.stdout.write(JSON.stringify({provider: 'Pixelbolt', version: manifest.version, frames: result}) + '\n');
}
main().catch(error => { process.stderr.write(error.message + '\n'); process.exitCode = 1; });

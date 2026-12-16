import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {spawnSync} from 'node:child_process';
import {createHash} from 'node:crypto';
import {fileURLToPath} from 'node:url';

const [pixelboltRoot, sourcePath] = process.argv.slice(2);
if (!pixelboltRoot || !sourcePath) throw new Error('Provide the Pixelbolt root and the image library JSON path');
const bitmap = JSON.parse(readFileSync(sourcePath, 'utf8')).bitmap;
assert.deepEqual([bitmap.width, bitmap.height, bitmap.rgba8888.length], [54,76,14]);
const symbols = 'abcdefghijklmn';
const line = row => row.map(i => i === 0 ? '.' : symbols[i]).join('');
const band = (lo, hi, dy) => ({op:'grid', x:0, y:lo+dy, rows:bitmap.rows.slice(lo,hi).map(line)});
const frames = [{name:'guarda',durationMs:500,ops:[band(0,76,0)]},
  {name:'flexao',durationMs:150,ops:[band(0,53,1),band(54,76,0)]},
  {name:'baixa',durationMs:300,ops:[band(0,49,2),band(50,53,1),band(54,76,0)]},
  {name:'retorno',durationMs:150,from:'flexao',ops:[]}];
const processResult = spawnSync(process.execPath, [fileURLToPath(new URL('./index.mjs', import.meta.url)), pixelboltRoot],
  {input:JSON.stringify({bitmap, frames, transparentIndex:0}), encoding:'utf8'});
assert.equal(processResult.status, 0, processResult.stderr);
const rendered = JSON.parse(processResult.stdout).frames;
assert.deepEqual(rendered.map(frame => frame.durationMs), [500,150,300,150]);
const result = rendered.map(f => f.bitmap);
const hashes = result.map(b => createHash('sha256').update(JSON.stringify(b)).digest('hex'));
assert.deepEqual(hashes, ['bb96173f351a9437493b0a1bf651d4ae704463ed5f158a1eb00bf5464faede04',
  'd9b333e5a16f1bace2bb84c179ce7f83f5e54f0a42258073a4e5d34fe085ca38',
  '7bbcc96b49f87a64d20d33bd9ee7cb34d7ffce51c6741648569e740108637095',
  'd9b333e5a16f1bace2bb84c179ce7f83f5e54f0a42258073a4e5d34fe085ca38']);
for (const frame of result) assert.deepEqual(frame.rows.slice(54), bitmap.rows.slice(54));
console.log(JSON.stringify({hashes, sequence:[0,1,2,1], durationsMs:[500,150,300,150]}));

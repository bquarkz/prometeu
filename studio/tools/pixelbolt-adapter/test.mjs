import assert from 'node:assert/strict';
import {spawnSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';

const root = process.env.PIXELBOLT_ROOT;
if (!root) throw new Error('PIXELBOLT_ROOT must point to Pixelbolt 0.23.0');
const bitmap = {schemaVersion: 1, width: 8, height: 6,
  rgba8888: ['00000000','182843FF','C68C54FF','FFE0A0FF','182843FF','73452300','FF8833FF'],
  rows: [[5,0,1,1,1,1,0,0],[0,1,2,2,2,2,4,0],[0,1,2,3,1,2,4,0],
    [0,1,2,2,2,2,4,0],[0,0,1,1,1,4,0,0],[0,0,1,0,0,4,0,0]]};
const symbols = 'abcdefg';
const frames = [{name:'base', durationMs:500, ops:[{op:'grid', x:0, y:0, rows:bitmap.rows.map(r => r.map(i => symbols[i]).join(''))}]},
  {name:'oposta', durationMs:150, from:'base', flipX:true, ops:[]},
  {name:'pisca', durationMs:300, from:'oposta', ops:[{op:'grid',x:4,y:2,rows:['g']}]}];
const run = input => spawnSync(process.execPath, [fileURLToPath(new URL('./index.mjs', import.meta.url)), root],
  {input:JSON.stringify(input), encoding:'utf8'});
const good = run({bitmap, frames, transparentIndex:0});
assert.equal(good.status, 0, good.stderr);
const output = JSON.parse(good.stdout);
const reversed = bitmap.rows.map(r => r.toReversed());
assert.deepEqual(output.frames.map(f => f.bitmap.rows), [bitmap.rows, reversed,
  reversed.map((r,y) => r.map((v,x) => x === 4 && y === 2 ? 6 : v))]);
const partial = structuredClone(bitmap); partial.rgba8888[6] = 'FF883380';
const bad = run({bitmap:partial, frames, transparentIndex:0});
assert.notEqual(bad.status, 0);
assert.match(bad.stderr, /Frame 2 at \(4, 2\)/);
const opaque = {schemaVersion:1,width:1,height:1,rgba8888:['FFFFFFFF'],rows:[[0]]};
const solid = run({bitmap:opaque,transparentIndex:0,frames:[{name:'solid',durationMs:100,ops:[{op:'grid',x:0,y:0,rows:['a']}]}]});
assert.equal(solid.status, 0, solid.stderr);
assert.deepEqual(JSON.parse(solid.stdout).frames[0].bitmap, opaque);
console.log('Indexed round trip, mirrored frame, opaque edit and incompatible alpha verified');

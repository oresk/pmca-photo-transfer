/* Tests for web/core.js — the pure half of the page, no browser involved.
 *
 *   node --test tools/test-web.mjs
 *
 * This exists because the thumbnail-padding heuristic and the RAW+JPEG pairing
 * are the two places where a small mistake looks fine on the camera's LCD and
 * wrong on the phone, and they are the only parts of the page that can be
 * checked without a phone, a camera and a card.
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const PT = require('../web/core.js');

test('bytes: three units, rounded the way the grid prints them', () => {
  assert.equal(PT.bytes(0), '0 B');
  assert.equal(PT.bytes(1023), '1023 B');
  assert.equal(PT.bytes(1024), '1 KB');
  assert.equal(PT.bytes(1536), '2 KB');
  assert.equal(PT.bytes(1024 * 1024 - 1), '1024 KB');
  assert.equal(PT.bytes(1024 * 1024), '1.0 MB');
  assert.equal(PT.bytes(24 * 1024 * 1024), '24 MB');
});

test('shapeOf: the three shapes a camera writes, within 2%', () => {
  assert.equal(PT.shapeOf(1.5), 1.5);
  assert.equal(PT.shapeOf(4 / 3), 4 / 3);
  assert.equal(PT.shapeOf(16 / 9), 16 / 9);
  assert.equal(PT.shapeOf(0.666), 1.5, 'portrait is the same shape');
  assert.equal(PT.shapeOf(1.0), 0, 'a square is not a camera shape');
  assert.equal(PT.shapeOf(2.2), 0);
  assert.equal(PT.shapeOf(1.51), 1.5, 'inside the tolerance');
  assert.equal(PT.shapeOf(1.56), 0, 'outside the tolerance');
});

test('baseName: DCF paths', () => {
  assert.equal(PT.baseName('DCIM/100MSDCF/DSC06395.ARW'), 'DSC06395.ARW');
  assert.equal(PT.baseName('DSC06395.ARW'), 'DSC06395.ARW');
});

test('group: a RAW+JPEG pair is one tile, main is the JPEG', () => {
  const shots = PT.group([
    { p: 'DCIM/100MSDCF/DSC00001.JPG', s: 100, t: 1000, k: 'jpg' },
    { p: 'DCIM/100MSDCF/DSC00001.ARW', s: 500, t: 1000, k: 'arw' },
    { p: 'DCIM/100MSDCF/DSC00002.JPG', s: 200, t: 2000, k: 'jpg' },
  ]);
  assert.equal(shots.length, 2);
  // newest first
  assert.equal(shots[0].main.p, 'DCIM/100MSDCF/DSC00002.JPG');
  assert.equal(shots[0].pair, false);
  assert.equal(shots[1].pair, true);
  assert.equal(shots[1].kind, 'pair');
  assert.equal(shots[1].main.k, 'jpg');
  assert.equal(shots[1].size, 100);
  assert.equal(shots[1].raw.p, 'DCIM/100MSDCF/DSC00001.ARW');
});

test('group: a RAW on its own is still its own tile', () => {
  const shots = PT.group([
    { p: 'DCIM/100MSDCF/DSC00003.ARW', s: 500, t: 3000, k: 'arw' },
  ]);
  assert.equal(shots.length, 1);
  assert.equal(shots[0].pair, false);
  assert.equal(shots[0].kind, 'arw');
  assert.equal(shots[0].main.s, 500);
});

test('group: clips sharing a stem with a photo stay separate when kinds differ', () => {
  // a clip's thumbnail must not swallow a photo, and the newest timestamp wins
  const shots = PT.group([
    { p: 'PRIVATE/M4ROOT/CLIP/C0001.MP4', s: 900, t: 5000, k: 'mp4' },
    { p: 'DCIM/100MSDCF/DSC00004.JPG', s: 100, t: 4000, k: 'jpg' },
  ]);
  assert.equal(shots.length, 2);
  assert.equal(shots[0].main.k, 'mp4');
  assert.equal(shots[0].t, 5000);
});

test('dayLabel: today and yesterday by name, older by full date with year', () => {
  const now = Date.now();
  assert.equal(PT.dayLabel(now), 'Today');
  assert.equal(PT.dayLabel(now - 864e5), 'Yesterday');
  const old = new Date(2020, 10, 17, 12, 0, 0).getTime();
  assert.match(PT.dayLabel(old), /2020/);
  assert.match(PT.dayLabel(old), /17/);
});

test('when: today carries a time', () => {
  assert.match(PT.when(Date.now()), /^Today /);
  assert.match(PT.when(Date.now() - 864e5), /^Yesterday /);
});

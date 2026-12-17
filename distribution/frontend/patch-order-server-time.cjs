'use strict';

/**
 * patch-order-server-time.cjs
 *
 * Problem: orders app and medications app 12.3.4 stamp "now" orders with the browser's clock.
 *   When the device clock is ahead of the server, the server refuses the order with
 *   "The encounter datetime should be before the current date."
 *
 * Fix: for orders that start today, send no date, so the server stamps them with its own clock.
 *   A start date on another day is still sent as chosen. Upstream fixed this in
 *   openmrs-esm-patient-chart #3507, which no 12.3.x release contains.
 *
 * Runs after patch-patient-orders.cjs, whose -liberia1 directory it renames to -liberia2.
 */

const fs = require('node:fs');
const path = require('node:path');

const version = '12.3.4';
const lock = '__liberiaEmrOrderServerTime';

const count = (source, text) => source.split(text).length - 1;

// getEarliestStartDate(orders, now = new Date()) in the order basket.
const earliestAnchor =
  'function t(e){var n=arguments.length>1&&void 0!==arguments[1]?arguments[1]:new Date;return e.reduce(function(e,n){' +
  'var a,t,r=null!=(a=n.scheduledDate)?a:n.startDate;if(!r)return e;' +
  'var o=(null!=(t=Date)&&"u">typeof Symbol&&t[Symbol.hasInstance]?!!t[Symbol.hasInstance](r):r instanceof t)?r:new Date(r);' +
  'return o<e?o:e},n)}';
// undefined when no order has a start date on another day: the server then sets the encounter time.
const earliestReplacement =
  'function t(e){/* ' + lock + ' */var n=new Date;return e.reduce(function(e,a){' +
  'var t=null!=a.scheduledDate?a.scheduledDate:a.startDate;if(!t)return e;' +
  'var r=new Date(t);if(r>n||r.toDateString()===n.toDateString())return e;' +
  'return!e||r<e?r:e},void 0)}';

// The drug order payload: {scheduledDate, urgency} | {dateActivated} | {}.
const startDatePattern =
  /([A-Za-z])\?\1>new Date\?(\{scheduledDate:\(0,[a-z]\.toOmrsIsoString\)\(\1\),urgency:"ON_SCHEDULED_DATE"\}:\{dateActivated:\(0,[a-z]\.toOmrsIsoString\)\(\1\)\}):\{\}/g;

function patchEarliest(source) {
  return source.replace(earliestAnchor, () => earliestReplacement);
}

function patchStartDate(source) {
  return source.replace(
    startDatePattern,
    (_, date, payload) =>
      `${date}&&${date}.toDateString()!==(new Date).toDateString()?${date}>new Date?${payload}:{/* ${lock} */}`,
  );
}

const apps = [
  {
    from: `openmrs-esm-patient-orders-app-${version}-liberia1`,
    to: `openmrs-esm-patient-orders-app-${version}-liberia2`,
    earliest: 1,
    startDate: 2,
  },
  {
    from: `openmrs-esm-patient-medications-app-${version}`,
    to: `openmrs-esm-patient-medications-app-${version}-liberia1`,
    earliest: 0,
    startDate: 2,
  },
];

/** Returns the changed files. Throws when an anchor count differs from the pinned bundle. */
function patchSources(sources, app) {
  let earliest = 0;
  let startDate = 0;
  const changed = new Map();
  for (const [name, source] of sources) {
    if (source.includes(lock)) {
      throw new Error(`${name} is already patched`);
    }
    earliest += count(source, earliestAnchor);
    startDate += (source.match(startDatePattern) ?? []).length;
    const patched = patchStartDate(patchEarliest(source));
    if (patched !== source) {
      changed.set(name, patched);
    }
  }
  if (earliest !== app.earliest || startDate !== app.startDate) {
    throw new Error(
      `${app.from}: expected ${app.earliest} basket and ${app.startDate} start date anchors, found ${earliest} and ${startDate}`,
    );
  }
  return changed;
}

function main(spaDir = process.env.SPA_DIR || '/app/spa') {
  const importMapPath = path.join(spaDir, 'importmap.json');
  let importMap = fs.readFileSync(importMapPath, 'utf8');
  const work = apps.map((app) => {
    const dir = path.join(spaDir, app.from);
    if (!fs.existsSync(dir)) {
      throw new Error(`Expected ${dir}; check the pinned version and the patch order`);
    }
    if (count(importMap, `${app.from}/`) !== 1 || importMap.includes(app.to)) {
      throw new Error(`Expected exactly one unpatched ${app.from} import-map entry`);
    }
    const files = fs.readdirSync(dir).filter((name) => name.endsWith('.js'));
    const sources = new Map(files.map((name) => [name, fs.readFileSync(path.join(dir, name), 'utf8')]));
    return { app, dir, changed: patchSources(sources, app) };
  });
  // Nothing is written until every anchor in both apps has been checked.
  for (const { app, dir, changed } of work) {
    for (const [name, source] of changed) {
      fs.writeFileSync(path.join(dir, name), source);
    }
    importMap = importMap.replace(`${app.from}/`, `${app.to}/`);
    const target = path.join(spaDir, app.to);
    // Overlay filesystems refuse to rename a directory from a lower layer.
    fs.cpSync(dir, target, { recursive: true });
    fs.rmSync(dir, { recursive: true, force: true });
    console.log(`${app.to}: ${[...changed.keys()].join(', ')}`);
  }
  fs.writeFileSync(importMapPath, importMap);
}

if (require.main === module) {
  main();
}

module.exports = { apps, earliestAnchor, lock, patchEarliest, patchSources, patchStartDate };

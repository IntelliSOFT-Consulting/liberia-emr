'use strict';

/**
 * patch-picked-dates.cjs (LE-686)
 *
 * Problem (upstream, in the apps listed below): a date that is picked without a time is midnight in the
 * browser's time zone, and is sent and read as that moment. The server keeps Africa/Monrovia, which is UTC.
 * A date picked in Nairobi is 21:00 of the day before on the server, at any hour.
 *
 * Fix: a picked date is sent as midnight on the server, which is what a browser in Liberia sends. Where an
 * app shows or edits such a date, it is shown as that day. A date with a time stays the exact moment, and a
 * saved date that nobody changes is sent back as it was. In a browser on UTC nothing changes.
 *
 * The server's zone is set in distribution/compose (-Duser.timezone); form-dates.test.ts checks that it is
 * still UTC. LE-684 did the same for the visit date of forms (patch-form-engine-visit-date.cjs).
 *
 * Runs after every other patch of these apps. To drop an app, remove its entry from `apps`.
 */

const fs = require('node:fs');
const path = require('node:path');

const lock = '__liberiaEmrPickedDates';

// The two functions below are serialised into the bundles, so they use no other name.

/**
 * The moment to send. `saved` is what the server holds now, if the record is being edited. `later` is true
 * where a future date is normal. Elsewhere today's date can still be to come on the server, just after
 * midnight east of UTC, and the server would refuse it: then the present moment is sent.
 */
function sendDay(value, saved, later) {
  if (!value) {
    return value;
  }
  const date = new Date(value);
  const midnight = new Date(date.getFullYear(), date.getMonth(), date.getDate());
  if (date.getTime() !== midnight.getTime() || (saved && date.getTime() === new Date(saved).getTime())) {
    return date;
  }
  const day = Date.UTC(date.getFullYear(), date.getMonth(), date.getDate());
  return new Date(!later && date.getTime() <= Date.now() ? Math.min(day, Date.now()) : day);
}

/**
 * The moment to show: midnight in this browser of the day that the server holds. West of UTC that can still
 * be to come. Unless `later` is true it is then shown as it is, because the forms refuse a future date.
 */
function showDay(date, later) {
  const day = new Date(date.getUTCFullYear(), date.getUTCMonth(), date.getUTCDate());
  return date.getTime() % 86400000 !== 0 || (!later && day.getTime() > Date.now()) ? date : day;
}

const send = (value, saved = 'null', later = false) => `(${sendDay.toString()})(${value},${saved},${later})`;
const show = (date, later = false) => `(${showDay.toString()})(${date},${later})`;

// In a text to find, <x> and ID are names that the minifier chose, and ~ is up to 400 other characters.
// <x> can be used in the replacement as g.x. Everything else is literal.
const pattern = (text) =>
  new RegExp(
    text
      .replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
      .replace(/<(\w+)>/g, (_, name) => `(?<${name}>[\\w$]+)`)
      .replace(/ID/g, '[\\w$]+')
      .replace(/~/g, '.{0,400}?'),
    'g',
  );

/** `count` is how often the text occurs in the whole pinned app. */
const rule = (name, count, find, replace) => ({
  name,
  count,
  find: pattern(find),
  replace: (...match) => replace(match.at(-1), match[0]),
});

// Shared by the orders and tests apps, and by the orders and medications apps.
const scheduledOrder = (count) =>
  rule('scheduled date of an order', count, 'scheduledDate:<o>.scheduledDate?(0,<m>.toOmrsIsoString)(<p>.scheduledDate):null', (g) =>
    `scheduledDate:${g.o}.scheduledDate?(0,${g.m}.toOmrsIsoString)(${send(`${g.p}.scheduledDate`, 'null', true)}):null`);
const drugOrder = [
  rule('start date of a drug order', 2,
    '{scheduledDate:(0,<m>.toOmrsIsoString)(<d>),urgency:"ON_SCHEDULED_DATE"}:{dateActivated:(0,<n>.toOmrsIsoString)(<e>)}',
    (g) =>
      `{scheduledDate:(0,${g.m}.toOmrsIsoString)(${send(g.d, 'null', true)}),urgency:"ON_SCHEDULED_DATE"}:` +
      `{dateActivated:(0,${g.n}.toOmrsIsoString)(${send(g.e)})}`),
  rule('scheduled date of a drug order that is revised', 2,
    '&&<o>.scheduledDate?new Date(<p>.scheduledDate):null;return <d>&&<e>><n>?<f>:null}',
    (g, text) => text.replace(/\?[\w$]+:null\}$/, () => `?${show(g.f, true)}:null}`)),
];

const apps = [
  {
    name: 'esm-patient-programs-app-12.3.4', from: '', to: '-liberia1',
    rules: [
      rule('enrolment and completion dates sent', 1,
        'dateEnrolled:<a>?ID()(<b>).format():null,dateCompleted:<c>?ID()(<d>).format():null,<rest>:~new AbortController,!<saved>)return',
        (g, text) => text
          .replace(`()(${g.b}).format()`, () => `()(${send(g.b, `${g.saved}&&${g.saved}.dateEnrolled`)}).format()`)
          .replace(`()(${g.d}).format():null,${g.rest}`, () => `()(${send(g.d, `${g.saved}&&${g.saved}.dateCompleted`)}).format():null,${g.rest}`)),
      rule('enrolment date in the form', 1, '(0,<m>.parseDate)(<e>.dateEnrolled)', (_, text) => show(text)),
      rule('completion date in the form', 1, '(0,<m>.parseDate)(<e>.dateCompleted)', (_, text) => show(text)),
      rule('enrolment date in the lists', 4, 'formatDatetime)(new Date(<e>.dateEnrolled))', (g) =>
        `formatDatetime)(${show(`new Date(${g.e}.dateEnrolled)`)})`),
      rule('completion date in the lists', 4, 'formatDate)(new Date(<e>.dateCompleted))', (g) =>
        `formatDate)(${show(`new Date(${g.e}.dateCompleted)`)})`),
    ],
  },
  {
    name: 'esm-patient-conditions-app-12.3.4', from: '', to: '-liberia1',
    rules: [
      rule('dates of a new condition', 1,
        'abatementDateTime:<a>("abatementDateTime")?ID()(ID("abatementDateTime")).format():null,onsetDateTime:ID("onsetDateTime")?ID()(ID("onsetDateTime")).format():null',
        (g, text) => text
          .replace(`()(${g.a}("abatementDateTime"))`, () => `()(${send(`${g.a}("abatementDateTime")`)})`)
          .replace(`()(${g.a}("onsetDateTime"))`, () => `()(${send(`${g.a}("onsetDateTime")`)})`)),
      rule('dates of an edited condition', 1,
        '<a>("abatementDateTime")?ID()(ID("abatementDateTime")).format():ID:null,onsetDateTime:ID("onsetDateTime")?ID()(ID("onsetDateTime")).format():null,~)(null==<saved>?void 0:ID.id',
        (g, text) => text
          .replace(`()(${g.a}("abatementDateTime"))`, () => `()(${send(`${g.a}("abatementDateTime")`, `${g.saved}&&${g.saved}.abatementDateTime`)})`)
          .replace(`()(${g.a}("onsetDateTime"))`, () => `()(${send(`${g.a}("onsetDateTime")`, `${g.saved}&&${g.saved}.onsetDateTime`)})`)),
      rule('onset date in the form', 1, 'new Date(null==<c>?void 0:<d>.onsetDateTime)', (_, text) => show(text)),
      rule('end date in the form', 1, 'new Date(null==<c>?void 0:<d>.abatementDateTime)', (_, text) => show(text)),
      rule('onset date in the lists', 4, 'formatDate)((0,<m>.parseDate)(<e>.onsetDateTime)', (g) =>
        `formatDate)(${show(`(0,${g.m}.parseDate)(${g.e}.onsetDateTime)`)}`),
    ],
  },
  {
    // After patch-patient-orders.cjs and patch-order-server-time.cjs, which wrote the "encounter" text.
    name: 'esm-patient-orders-app-12.3.4', from: '-liberia2', to: '-liberia3',
    rules: [
      scheduledOrder(12),
      ...drugOrder,
      rule('scheduled date of an order that is revised', 4, 'scheduledDate:<o>.scheduledDate?new Date(<p>.scheduledDate):null', (g) =>
        `scheduledDate:${g.o}.scheduledDate?${show(`new Date(${g.p}.scheduledDate)`, true)}:null`),
      rule('encounter of orders that start on an earlier day', 1,
        'if(r>n||r.toDateString()===n.toDateString())return e;return!e||r<e?r:e',
        () => `if(r>n||r.toDateString()===n.toDateString())return e;r=${send('r')};return!e||r<e?r:e`),
    ],
  },
  {
    // After patch-order-server-time.cjs.
    name: 'esm-patient-medications-app-12.3.4', from: '-liberia1', to: '-liberia2',
    rules: [
      ...drugOrder,
      rule('start date in the lists', 2, 'formatDate)(new Date(<e>.scheduledDate||<f>.dateActivated))', (g) =>
        `formatDate)(${show(`new Date(${g.e}.scheduledDate||${g.f}.dateActivated)`, true)})`),
    ],
  },
  { name: 'esm-patient-tests-app-12.3.4', from: '', to: '-liberia1', rules: [scheduledOrder(6)] },
  {
    name: 'esm-patient-chart-app-12.3.4', from: '', to: '-liberia1',
    rules: [
      rule('date of death', 2, '{dead:!0,deathDate:<d>||null}', (g) => `{dead:!0,deathDate:${send(g.d)}||null}`),
    ],
  },
  {
    name: 'esm-patient-banner-app-12.3.4', from: '', to: '-liberia1',
    rules: [
      rule('date of death in the banner', 2, '(0,<m>.parseDate)(null==<p>?void 0:<q>.deceasedDateTime)', (_, text) => show(text)),
    ],
  },
  {
    name: 'esm-patient-task-list-app-12.3.4', from: '', to: '-liberia1',
    rules: [
      rule('due date sent', 1, '{type:"DATE",date:(0,<m>.parseDate)(<e>.dueDate)}', (g) =>
        `{type:"DATE",date:${send(`(0,${g.m}.parseDate)(${g.e}.dueDate)`, 'null', true)}}`),
      rule('due date in the form', 1, '<m>.message,value:<a>.value?new Date(<b>.value):void 0', (g, text) =>
        text.replace(`new Date(${g.b}.value)`, (date) => show(date, true))),
      rule('due date in the details', 1, '{type:"DATE",dueDate:(0,<m>.formatDate)(<t>.dueDate.date', (g) =>
        `{type:"DATE",dueDate:(0,${g.m}.formatDate)(${show(`${g.t}.dueDate.date`, true)}`),
      rule('due date in the overdue check', 1, 'var <d>=<t>.dueDate.date;if(!<e>)return!1;', (g, text) =>
        `${text}${g.d}=${show(g.d, true)};`),
    ],
  },
  {
    name: 'esm-appointments-app-11.1.0', from: '', to: '-liberia1',
    rules: [
      rule('date the appointment was issued, sent', 1, '?<saved>.uuid:void 0,dateAppointmentScheduled:<m>()(<d>).format()', (g, text) =>
        text.replace(`()(${g.d}).format()`, () => `()(${send(g.d, `${g.saved}&&${g.saved}.dateAppointmentScheduled`)}).format()`)),
      rule('date the appointment was issued, in the form', 1, 'new Date(null==<a>?void 0:<b>.dateAppointmentScheduled)', (_, text) => show(text)),
    ],
  },
  {
    // After patch-dispensing-pharmacy.cjs.
    name: 'esm-dispensing-app-1.11.1', from: '-liberia2', to: '-liberia3',
    rules: [
      rule('dispensing date in the form', 1,
        'var <n>=<q>.whenHandedOver?<y>()(ID.whenHandedOver):null,<t>=ID()(<e>);<u>({whenHandedOver:(null==ID?void 0:ID.isSame(ID,"day"))?ID.toISOString():ID.toISOString()})},value:ID()(ID.whenHandedOver).toDate()',
        (g) => {
          const shown = show(`new Date(${g.q}.whenHandedOver)`);
          return `var ${g.n}=${g.q}.whenHandedOver?${g.y}()(${shown}):null,${g.t}=${g.y}()(${g.e});` +
            `${g.u}({whenHandedOver:${send(`((null==${g.n}?void 0:${g.n}.isSame(${g.t},"day"))?${g.n}:${g.t}).toISOString()`)}.toISOString()})},` +
            `value:${g.q}.whenHandedOver?${shown}:${g.y}()().toDate()`;
        }),
      rule('dispensing date in the history', 2, '(0,<m>.formatDatetime)((0,<n>.parseDate)(<e>.whenHandedOver))', (g) =>
        `(0,${g.m}.formatDatetime)(${show(`(0,${g.n}.parseDate)(${g.e}.whenHandedOver)`)})`),
    ],
  },
];

/** Returns the changed files. Throws unless every rule matches exactly as often as in the pinned app. */
function patchSources(sources, app) {
  const found = app.rules.map(() => 0);
  const changed = new Map();
  for (const [file, source] of sources) {
    if (source.includes(lock)) {
      throw new Error(`${app.name}: ${file} is already patched`);
    }
    const patched = app.rules.reduce((text, { find, replace }, index) => {
      found[index] += [...text.matchAll(find)].length;
      return text.replace(find, replace);
    }, source);
    if (patched !== source) {
      changed.set(file, `/*${lock}*/${patched}`);
    }
  }
  app.rules.forEach(({ name, count }, index) => {
    if (found[index] !== count) {
      throw new Error(`${app.name}: expected the ${name} ${count} times, found ${found[index]}`);
    }
  });
  return changed;
}

const dirName = (app, suffix) => `openmrs-${app.name}${suffix}`;

function main(spaDir = process.env.SPA_DIR || '/app/spa') {
  const importMapPath = path.join(spaDir, 'importmap.json');
  let importMap = fs.readFileSync(importMapPath, 'utf8');
  const work = apps.map((app) => {
    const [from, to] = [dirName(app, app.from), dirName(app, app.to)];
    const dir = path.join(spaDir, from);
    if (!fs.existsSync(dir)) {
      throw new Error(`Expected ${dir}; check the pinned version and the patch order`);
    }
    if (importMap.split(`${from}/`).length !== 2 || importMap.includes(`${to}/`)) {
      throw new Error(`Expected exactly one unpatched ${from} import-map entry`);
    }
    const files = fs.readdirSync(dir).filter((name) => name.endsWith('.js'));
    return { from, to, changed: patchSources(new Map(files.map((name) => [name, fs.readFileSync(path.join(dir, name), 'utf8')])), app) };
  });
  // Nothing is written until every rule in every app has been checked.
  for (const { from, to, changed } of work) {
    for (const [name, source] of changed) {
      fs.writeFileSync(path.join(spaDir, from, name), source);
    }
    // Overlay filesystems refuse to rename a directory from a lower layer.
    fs.cpSync(path.join(spaDir, from), path.join(spaDir, to), { recursive: true });
    fs.rmSync(path.join(spaDir, from), { recursive: true, force: true });
    importMap = importMap.replace(`${from}/`, `${to}/`);
    console.log(`${to}: ${[...changed.keys()].join(', ')}`);
  }
  fs.writeFileSync(importMapPath, importMap);
}

if (require.main === module) {
  main();
}

module.exports = { apps, dirName, lock, main, patchSources, sendDay, showDay };

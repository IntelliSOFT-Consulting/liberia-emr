'use strict';

// node --test distribution/frontend/patch-picked-dates.test.cjs
// With PACKED_APPS=<directory with every app of `apps` as <app>/dist, from npm pack> it also patches the
// real bundles and checks that the texts below are taken from them.

const assert = require('node:assert/strict');
const { spawnSync } = require('node:child_process');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const test = require('node:test');
const dispensing = require('./patch-dispensing-pharmacy.cjs');
const serverTime = require('./patch-order-server-time.cjs');
const { apps, dirName, lock, main, patchSources, sendDay, showDay } = require('./patch-picked-dates.cjs');

const zones = [
  'Pacific/Honolulu', 'America/New_York', 'Africa/Monrovia', 'Africa/Nairobi', 'Asia/Tokyo', 'Pacific/Auckland',
];
const shortName = (app) => app.name.replace(/-app-.*/, '').replace(/^esm-(patient-)?/, '');

// The matched text of each rule, copied from the pinned bundles after the patches that run before.
const texts = {
  programs: {
    'enrolment and completion dates sent':
      'dateEnrolled:t?p()(t).format():null,dateCompleted:a?p()(a).format():null,location:i,states:o&&o!=(null==j?void 0:j.state.uuid)?[{state:{uuid:o}}]:[]},c.label=1;case 1:if(c.trys.push([1,7,,8]),l=new AbortController,!B)return',
    'enrolment date in the form': '(0,f.parseDate)(B.dateEnrolled)',
    'completion date in the form': '(0,f.parseDate)(B.dateCompleted)',
    'enrolment date in the lists': 'formatDatetime)(new Date(e.dateEnrolled))',
    'completion date in the lists': 'formatDate)(new Date(e.dateCompleted))',
  },
  conditions: {
    'dates of a new condition':
      'abatementDateTime:q("abatementDateTime")?c()(q("abatementDateTime")).format():null,onsetDateTime:q("onsetDateTime")?c()(q("onsetDateTime")).format():null',
    'dates of an edited condition':
      'q("abatementDateTime")?c()(q("abatementDateTime")).format():J:null,onsetDateTime:q("onsetDateTime")?c()(q("onsetDateTime")).format():null,patientId:z,userId:null==L||null==(e=L.user)?void 0:e.uuid},a.label=1;case 1:return a.trys.push([1,4,,5]),[4,(0,g.zh)(null==y?void 0:y.id',
    'onset date in the form': 'new Date(null==W?void 0:W.onsetDateTime)',
    'end date in the form': 'new Date(null==W?void 0:W.abatementDateTime)',
    'onset date in the lists': 'formatDate)((0,i.parseDate)(e.onsetDateTime)',
  },
  orders: {
    'scheduled date of an order': 'scheduledDate:e.scheduledDate?(0,r.toOmrsIsoString)(e.scheduledDate):null',
    'start date of a drug order':
      '{scheduledDate:(0,r.toOmrsIsoString)(k),urgency:"ON_SCHEDULED_DATE"}:{dateActivated:(0,r.toOmrsIsoString)(k)}',
    'scheduled date of a drug order that is revised': '&&e.scheduledDate?new Date(e.scheduledDate):null;return t&&t>n?t:null}',
    'scheduled date of an order that is revised': 'scheduledDate:e.scheduledDate?new Date(e.scheduledDate):null',
    'encounter of orders that start on an earlier day':
      'if(r>n||r.toDateString()===n.toDateString())return e;return!e||r<e?r:e',
  },
  medications: {
    'start date of a drug order':
      '{scheduledDate:(0,r.toOmrsIsoString)(k),urgency:"ON_SCHEDULED_DATE"}:{dateActivated:(0,r.toOmrsIsoString)(k)}',
    'scheduled date of a drug order that is revised': '&&e.scheduledDate?new Date(e.scheduledDate):null;return t&&t>n?t:null}',
    'start date in the lists': 'formatDate)(new Date(e.scheduledDate||e.dateActivated))',
  },
  tests: { 'scheduled date of an order': 'scheduledDate:e.scheduledDate?(0,o.toOmrsIsoString)(e.scheduledDate):null' },
  chart: { 'date of death': '{dead:!0,deathDate:e||null}' },
  banner: { 'date of death in the banner': '(0,t.parseDate)(null==b?void 0:b.deceasedDateTime)' },
  'task-list': {
    'due date sent': '{type:"DATE",date:(0,s.parseDate)(e.dueDate)}',
    'due date in the form': 'n.message,value:a.value?new Date(a.value):void 0',
    'due date in the details': '{type:"DATE",dueDate:(0,s.formatDate)(h.dueDate.date',
    'due date in the overdue check': 'var n=e.dueDate.date;if(!n)return!1;',
  },
  appointments: {
    'date the appointment was issued, sent': '?S.uuid:void 0,dateAppointmentScheduled:r()(u).format()',
    'date the appointment was issued, in the form': 'new Date(null==S?void 0:S.dateAppointmentScheduled)',
  },
  dispensing: {
    'dispensing date in the form':
      'var n=Q.whenHandedOver?y()(Q.whenHandedOver):null,t=y()(e);L({whenHandedOver:(null==n?void 0:n.isSame(t,"day"))?n.toISOString():t.toISOString()})},value:y()(Q.whenHandedOver).toDate()',
    'dispensing date in the history': '(0,a.formatDatetime)((0,a.parseDate)(e.whenHandedOver))',
  },
};

/** The patched text of a rule. */
const patched = (app, name) => {
  const { find, replace } = apps.find((entry) => shortName(entry) === app).rules.find((entry) => entry.name === name);
  const text = texts[app][name].replace(find, replace);
  assert.notEqual(text, texts[app][name], `${app}: ${name}`);
  return text;
};

/** Every patched text, put back into the smallest piece of code that runs it. */
const code = () => {
  const p = patched;
  const [newCondition, editedCondition] = [p('conditions', 'dates of a new condition'), p('conditions', 'dates of an edited condition')];
  const programsSent = p('programs', 'enrolment and completion dates sent').split(',location:i')[0];
  return `
    const api={parseDate:(v)=>new Date(v),formatDate:(v)=>v,formatDatetime:(v)=>v,toOmrsIsoString:(v)=>iso(v)};
    const f=api,i=api,r=api,s=api,o=api,a=api;
    const dayjs=()=>(v)=>{const d=v===undefined?new Date():new Date(v);return{format:()=>iso(d),toDate:()=>d,toISOString:()=>d.toISOString(),
      isSame:(other)=>d.toDateString()===other.toDate().toDateString()}};
    const app={
      programs:{
        send:(t,a,B)=>{const p=dayjs;return {${programsSent}}},
        form:(B)=>[${p('programs', 'enrolment date in the form')},${p('programs', 'completion date in the form')}],
        list:(e)=>[(0,f.${p('programs', 'enrolment date in the lists')},(0,f.${p('programs', 'completion date in the lists')}],
      },
      conditions:{
        create:(v)=>{const c=dayjs,q=(k)=>v[k];return {${newCondition}}},
        edit:(v,y)=>{const c=dayjs,q=(k)=>v[k],J=null;return {abatementDateTime:true?${editedCondition.split(',patientId:z')[0]}}},
        form:(W)=>[${p('conditions', 'onset date in the form')},${p('conditions', 'end date in the form')}],
        list:(e)=>(0,i.${p('conditions', 'onset date in the lists')}),
      },
      orders:{
        send:(e)=>({${p('orders', 'scheduled date of an order')}}),
        drug:(k)=>k>new Date?${p('orders', 'start date of a drug order')},
        revise:(e)=>({${p('orders', 'scheduled date of an order that is revised')}}).scheduledDate,
        reviseDrug:(e,n)=>{let t=true${p('orders', 'scheduled date of a drug order that is revised')},
        encounter:(days)=>{const n=new Date;return days.reduce((e,t)=>{let r=new Date(t);${p('orders', 'encounter of orders that start on an earlier day')}},undefined)},
      },
      medications:{
        drug:(k)=>k>new Date?${p('medications', 'start date of a drug order')},
        revise:(e,n)=>{let t=true${p('medications', 'scheduled date of a drug order that is revised')},
        list:(e)=>(0,f.${p('medications', 'start date in the lists')},
      },
      tests:{send:(e)=>({${p('tests', 'scheduled date of an order')}})},
      chart:{send:(e)=>(${p('chart', 'date of death')})},
      banner:{show:(b)=>{const t=api;return ${p('banner', 'date of death in the banner')}}},
      tasks:{
        send:(e)=>(${p('task-list', 'due date sent')}).date,
        form:(a)=>{const n={};return [${p('task-list', 'due date in the form').replace('value:', '')}][1]},
        details:(h)=>(${p('task-list', 'due date in the details')})}).dueDate,
        overdue:(e)=>{${p('task-list', 'due date in the overdue check')}return n},
      },
      appointments:{
        send:(u,S)=>{const r=dayjs;return {uuid:S${p('appointments', 'date the appointment was issued, sent')}}},
        form:(S)=>${p('appointments', 'date the appointment was issued, in the form')},
      },
      dispensing:{
        picker:(Q)=>{const y=dayjs;let L;const props={onChange:(e)=>{let sent;L=(v)=>{sent=v};(function(){${p('dispensing', 'dispensing date in the form').replace('},value:', '})();return sent.whenHandedOver},value:')}};return props},
        list:(e)=>${p('dispensing', 'dispensing date in the history')},
      },
    };`;
};

/** Runs `body` in a browser in that zone, at that moment, and returns what it returns. */
const inZone = (TZ, now, body) => {
  const script = `
    const Real=Date;globalThis.Date=class extends Real{constructor(...v){v.length?super(...v):super(${JSON.stringify(now)})}static now(){return Real.parse(${JSON.stringify(now)})}};
    const pad=(n)=>String(Math.abs(n)).padStart(2,'0');
    const day=(d)=>[d.getFullYear(),pad(d.getMonth()+1),pad(d.getDate())].join('-');
    const iso=(v)=>{const d=new Date(v),z=-d.getTimezoneOffset();
      return day(d)+'T'+[d.getHours(),d.getMinutes(),d.getSeconds()].map(pad).join(':')+(z<0?'-':'+')+pad(Math.trunc(z/60))+':'+pad(z%60)};
    const pick=(text)=>{const [y,m,d]=text.split('-').map(Number);return new Date(y,m-1,d)};
    const utc=(v)=>v==null?v:new Date(v).toISOString();
    const sendDay=${sendDay},showDay=${showDay};
    ${code()}
    process.stdout.write(JSON.stringify((()=>{${body}})()));`;
  const { status, stdout, stderr } = spawnSync(process.execPath, ['-'], { encoding: 'utf8', input: script, env: { ...process.env, TZ } });
  assert.equal(status, 0, stderr);
  return JSON.parse(stdout);
};
const later = '2027-06-15T12:00:00Z';

test('every rule has a text here', () => {
  assert.deepEqual(
    Object.fromEntries(apps.map((app) => [shortName(app), app.rules.map(({ name }) => name).sort()])),
    Object.fromEntries(Object.entries(texts).map(([app, rules]) => [app, Object.keys(rules).sort()])),
  );
});

test('a picked day is sent as that day and shown as that day, also when the clocks change', () => {
  // New York, Auckland, and Cairo, where on 24 April 2026 the day starts at 01:00.
  const days = ['2026-12-10', '2026-03-08', '2026-11-01', '2026-04-05', '2026-09-27', '2026-04-24', '2024-02-29', '2026-01-01', '1965-07-01'];
  for (const zone of [...zones, 'Africa/Cairo', 'Pacific/Kiritimati']) {
    assert.deepEqual(
      inZone(zone, later, `return ${JSON.stringify(days)}.map((d)=>[utc(sendDay(pick(d))),day(showDay(sendDay(pick(d)))),showDay(sendDay(pick(d))).getTime()===pick(d).getTime()])`),
      days.map((d) => [`${d}T00:00:00.000Z`, d, true]),
      zone,
    );
  }
});

test('every app sends the picked day', () => {
  const day = '2026-12-10T00:00:00.000Z';
  for (const zone of zones) {
    const sent = inZone(zone, later, `
      const d=pick('2026-12-10'),both={onsetDateTime:d,abatementDateTime:d};
      return {
        programs:Object.values(app.programs.send(d,d,null)).map(utc),
        conditions:[app.conditions.create(both),app.conditions.edit(both,{})].flatMap(Object.values).map(utc),
        orders:[app.orders.send({scheduledDate:d}).scheduledDate,app.orders.send({scheduledDate:d.toISOString()}).scheduledDate,app.orders.drug(d).dateActivated,app.orders.encounter([d])].map(utc),
        medications:[utc(app.medications.drug(d).dateActivated)],
        tests:[utc(app.tests.send({scheduledDate:d}).scheduledDate)],
        chart:[JSON.parse(JSON.stringify(app.chart.send(d))).deathDate],
        tasks:[utc(app.tasks.send({dueDate:d.toISOString()}))],
        appointments:[utc(app.appointments.send(d).dateAppointmentScheduled)],
        dispensing:[app.dispensing.picker({whenHandedOver:'2026-12-12T09:00:00Z'}).onChange(d)],
      }`);
    assert.deepEqual(Object.keys(sent).length, 9);
    for (const [app, values] of Object.entries(sent)) {
      assert.deepEqual([...new Set(values)], [day], `${app} in ${zone}`);
    }
  }
});

test('every app shows the saved day', () => {
  for (const zone of zones) {
    const shown = inZone(zone, later, `
      const v='2026-12-10T00:00:00.000+0000',e={dateEnrolled:v,dateCompleted:v,onsetDateTime:v,abatementDateTime:v,scheduledDate:v,urgency:'ON_SCHEDULED_DATE',
        deceasedDateTime:v,whenHandedOver:v,dueDate:{date:new Date(v)},dateAppointmentScheduled:Date.parse(v)};
      const before=new Date('2026-12-01');
      return [...app.programs.form(e),...app.programs.list(e),...app.conditions.form(e),app.conditions.list(e),
        app.orders.revise(e),app.orders.reviseDrug(e,before),app.medications.revise(e,before),app.medications.list(e),
        app.medications.list({dateActivated:v}),app.banner.show(e),app.tasks.details(e),app.tasks.overdue(e),app.tasks.form({value:'2026-12-10'}),
        app.appointments.form(e),app.dispensing.list(e),app.dispensing.picker(e).value].map(day)`);
    assert.deepEqual(shown, Array(19).fill('2026-12-10'), zone);
  }
});

test('a date with a time stays the exact moment', () => {
  const moment = '2026-12-09T21:30:15.000Z';
  for (const zone of zones) {
    const values = inZone(zone, later, `
      const d=new Date('${moment}'),e={dateEnrolled:'${moment}',dateCompleted:'${moment}',scheduledDate:'${moment}',whenHandedOver:'${moment}',deceasedDateTime:'${moment}'};
      return [...Object.values(app.programs.send(d,d,null)),...app.programs.form(e),app.orders.drug(d).dateActivated,app.orders.encounter([d]),
        app.orders.revise(e),app.chart.send(d).deathDate,app.banner.show(e),app.appointments.send(d).dateAppointmentScheduled,app.dispensing.list(e),
        app.dispensing.picker(e).onChange(pick(day(d)))].map(utc)`);
    assert.deepEqual(values, Array(12).fill(moment), zone);
  }
});

test('nothing changes in Liberia', () => {
  assert.deepEqual(
    inZone('Africa/Monrovia', '2026-12-10T00:00:30Z', `
      return ['2026-12-10','2026-12-09','2026-12-11'].map(pick).concat(new Date('2026-12-09T23:59:59.123Z'))
        .flatMap((d)=>[sendDay(d,null,false),sendDay(d,null,true),showDay(d,false),showDay(d,true)].map((v)=>v.getTime()===d.getTime()))`),
    Array(16).fill(true),
  );
});

test("today's date is never sent as a later moment than now", () => {
  // 01:00 on 10 December in Nairobi, 22:00 on 9 December in Liberia.
  const now = '2026-12-09T22:00:00.000Z';
  const [recorded, scheduled, tomorrow] = inZone('Africa/Nairobi', now, `
    const d=pick('2026-12-10'),both={onsetDateTime:d,abatementDateTime:d};
    return [
      [...Object.values(app.programs.send(d,null,null)),...Object.values(app.conditions.create(both)),app.chart.send(d).deathDate,app.dispensing.picker({}).onChange(d)].map(utc),
      [app.tests.send({scheduledDate:d}).scheduledDate,app.tasks.send({dueDate:d.toISOString()})].map(utc),
      utc(app.programs.send(pick('2026-12-11'),null,null).dateEnrolled)]`);
  assert.deepEqual(recorded, [now, null, now, now, now, now]);
  assert.deepEqual(scheduled, Array(2).fill('2026-12-10T00:00:00.000Z'));
  // A day that is still to come here is sent as it is, so the server can refuse it.
  assert.equal(tomorrow, '2026-12-11T00:00:00.000Z');
  for (const zone of zones) {
    assert.equal(inZone(zone, now, 'const n=new Date;return sendDay(new Date(n.getFullYear(),n.getMonth(),n.getDate()),null,false)<=n'), true, zone);
    // The condition form refuses a later date than now.
    assert.equal(inZone(zone, now, "return app.conditions.form({onsetDateTime:'2026-12-09T00:00:00Z'})[0]<=new Date"), true, zone);
  }
  assert.equal(inZone('Pacific/Honolulu', '2026-12-10T02:00:00Z', "return app.conditions.form({onsetDateTime:'2026-12-10T00:00:00Z'})[0]<=new Date"), true);
});

test('a saved date that nobody changes is sent back as it was', () => {
  for (const zone of zones) {
    // Saved from Liberia, from Nairobi before this patch, and with a time.
    for (const saved of ['2026-12-10T00:00:00.000Z', '2026-12-09T21:00:00.000Z', '2026-12-09T21:30:15.000Z']) {
      for (const now of [later, '2026-12-10T00:30:00Z']) {
        const values = inZone(zone, now, `
          const v='${saved}',e={dateEnrolled:v,dateCompleted:v,onsetDateTime:v,abatementDateTime:v,dateAppointmentScheduled:Date.parse(v)};
          const [onsetDateTime,abatementDateTime]=app.conditions.form(e);
          return [...Object.values(app.programs.send(...app.programs.form(e),e)),
            ...Object.values(app.conditions.edit({onsetDateTime,abatementDateTime},e)),
            app.appointments.send(app.appointments.form(e),e).dateAppointmentScheduled].map(utc)`);
        assert.deepEqual(values, Array(5).fill(saved), `${saved} in ${zone} at ${now}`);
      }
    }
    // The task form keeps only the day that the server holds.
    assert.equal(inZone(zone, later, "return utc(app.tasks.send({dueDate:app.tasks.form({value:'2026-12-09'}).toISOString()}))"), '2026-12-09T00:00:00.000Z', zone);
  }
});

test('an empty date stays empty', () => {
  assert.deepEqual(
    inZone('Africa/Nairobi', later, `
      return [Object.values(app.programs.send(null,null,null)),Object.values(app.conditions.create({})),app.chart.send(null).deathDate,app.tests.send({}).scheduledDate,
        app.orders.encounter([])===undefined,utc(app.dispensing.picker({}).value)]`),
    [[null, null], [null, null], null, null, true, new Date(later).toISOString()],
  );
});

test('orders of one encounter never start before it', () => {
  // A revised order keeps its own time; the other order was picked for the next day.
  assert.deepEqual(
    inZone('Africa/Nairobi', later, "return utc(app.orders.encounter([pick('2026-12-08'),new Date('2026-12-07T22:30:00Z')]))"),
    '2026-12-07T22:30:00.000Z',
  );
});

/** A stand-in for each app: every text as often as the rule expects it. */
const standIn = (app) => [['1.js', app.rules.flatMap(({ name, count }) => Array(count).fill(texts[shortName(app)][name])).join('\n')], ['2.js', 'other']];

test('a changed bundle and a second run fail with the name of the app and the rule', () => {
  for (const app of apps) {
    const changed = patchSources(new Map(standIn(app)), app);
    assert.deepEqual([...changed.keys()], ['1.js']);
    assert.throws(() => patchSources(changed, app), /already patched/);
    for (const { name, count } of app.rules) {
      const text = texts[shortName(app)][name];
      const less = standIn(app).map(([file, source]) => [file, source.replace(text, '')]);
      assert.throws(() => patchSources(new Map(less), app), new RegExp(`${app.name}: expected the ${name} ${count} times, found ${count - 1}`));
    }
  }
});

const spaWith = (t, read) => {
  const spa = fs.mkdtempSync(path.join(os.tmpdir(), 'spa-'));
  t.after(() => fs.rmSync(spa, { recursive: true, force: true }));
  t.mock.method(console, 'log', () => {});
  for (const app of apps) {
    const dir = path.join(spa, dirName(app, app.from));
    fs.mkdirSync(dir);
    read(app, dir);
  }
  const imports = (suffix) => JSON.stringify({ imports: Object.fromEntries(apps.map((app) => [app.name, `./${dirName(app, app[suffix])}/app.js`])) });
  fs.writeFileSync(path.join(spa, 'importmap.json'), imports('from'));
  return { spa, imports };
};

test('the assembled apps move to new directories and import-map entries, or nothing is written', (t) => {
  const { spa, imports } = spaWith(t, (app, dir) => standIn(app).forEach(([file, source]) => fs.writeFileSync(path.join(dir, file), source)));
  const last = path.join(spa, dirName(apps.at(-1), apps.at(-1).from), '1.js');
  const source = fs.readFileSync(last, 'utf8');
  fs.writeFileSync(last, 'other');
  assert.throws(() => main(spa), /found 0/);
  assert.equal(fs.readFileSync(path.join(spa, 'importmap.json'), 'utf8'), imports('from'));
  assert.equal(fs.existsSync(path.join(spa, dirName(apps[0], apps[0].from))), true);

  fs.writeFileSync(last, source);
  main(spa);
  assert.equal(fs.readFileSync(path.join(spa, 'importmap.json'), 'utf8'), imports('to'));
  assert.deepEqual(fs.readdirSync(spa).sort(), ['importmap.json', ...apps.map((app) => dirName(app, app.to))].sort());
  assert.throws(() => main(spa), /check the pinned version and the patch order/);
});

test('the real bundles are patched, and hold the texts above', { skip: !process.env.PACKED_APPS && 'PACKED_APPS is not set' }, (t) => {
  const { spa } = spaWith(t, (app, dir) => {
    const dist = path.join(process.env.PACKED_APPS, app.name.replace(/-[\d.]+$/, ''), 'dist');
    let sources = new Map(fs.readdirSync(dist).filter((name) => name.endsWith('.js')).map((name) => [name, fs.readFileSync(path.join(dist, name), 'utf8')]));
    const earlier = serverTime.apps.find(({ from }) => from.includes(app.name));
    if (earlier) {
      sources = new Map([...sources, ...serverTime.patchSources(sources, earlier)]);
    } else if (shortName(app) === 'dispensing') {
      sources = new Map([...sources, ...dispensing.patchSources(sources)]);
    }
    for (const [name, text] of Object.entries(texts[shortName(app)])) {
      assert.ok([...sources.values()].some((source) => source.includes(text)), `${app.name}: ${name}`);
    }
    sources.forEach((source, name) => fs.writeFileSync(path.join(dir, name), source));
  });
  main(spa);
  for (const app of apps) {
    const dir = path.join(spa, dirName(app, app.to));
    const changed = fs.readdirSync(dir).filter((name) => name.endsWith('.js') && fs.readFileSync(path.join(dir, name), 'utf8').includes(lock));
    assert.ok(changed.length > 0, app.name);
    for (const name of changed) {
      assert.equal(spawnSync(process.execPath, ['--check', path.join(dir, name)]).status, 0, `${app.name}/${name}`);
    }
  }
});

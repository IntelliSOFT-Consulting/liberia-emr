'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const test = require('node:test');
const { fromDir, lock, main, patchSource, patchSources, toDir } = require('./patch-form-engine-refused-values.cjs');

// The functions the patch changes, as compiled in chunk 5708.js of 12.3.4 after the patches before it.
// nP is validateFieldValue, ns evaluates an expression.
const dependents =
  'function nT(e,D,n){let{formFields:g,methods:{setValue:l},updateFormField:o}=n;e.fieldDependents.forEach(e=>{let f=g.find(D=>D.id==e);ns(f,D).then(e=>{l(f.id,e);let{errors:a,warnings:r}=nP(f,e,D);' +
  'f.meta.submission||(f.meta.submission={}),f.meta.submission.errors=a,f.meta.submission.warnings=r,a.length||n.formFieldAdapters[f.type].transformFieldValue(f,e,n),o(f)})})}';
const renderer =
  'let nR=({M,D,u,m,t,s,A,a,_,l,w})=>{let x=e=>{let{errors:n,warnings:S}=nP(M,e,s());if(M.meta.submission&&(M.meta.submission.errors=void 0,M.meta.submission.warnings=void 0),t.length&&!n.length?(A(M.id),a([])):' +
  'n.length&&(a(n),_(M)),n.length||D.transformFieldValue(M,e,u),l(S),M.meta.groupId){let e=m.find(e=>e.id===M.meta.groupId);e&&(e.questions=e.questions.map(e=>e.id===M.id?M:e),w(e))}};return x};';
const validate =
  'function fG(e){let{formFields:D,formFieldValidators:n,patient:S,sessionMode:g,addInvalidField:t,updateFormField:a,methods:{getValues:r,trigger:l}}=e,o=r();return 0===D.filter(e=>!e.isHidden&&!e.isParentHidden&&' +
  '!e.isDisabled&&!e.meta.submission?.unspecified&&!e.meta.repeat?.wasDeleted).flatMap(e=>e.validators?.flatMap(r=>{let l=n[r.type];if(l){let n=l.validate(e,o[e.id],{formFields:D,values:o,expressionContext:{patient:S,mode:g},...r})' +
  '.filter(e=>"error"===e.resultType);return n.length&&(e.meta.submission={...e.meta.submission,errors:n},a(e),t(e)),n}})).filter(e=>!!e).length}';
const bundle = dependents + renderer + validate;
const patched = patchSource('5708.js', bundle);

const isEmpty = (value) => value === undefined || value === null || value === '' || value.length === 0;

/**
 * A form as the engine keeps it: a flat list of fields, and groups with their own copy of theirs. `max` refuses a
 * number above the value of the field it names. `calc` is the value a field gets when another one changes.
 */
function form(source, fields, { saved = {} } = {}) {
  const { nR, nT, fG } = (0, eval)(`(function(scope){with(scope){${source};return{nR,nT,fG}}})`)({
    nP: (field, value, now) => ({ errors: check(field, value, now), warnings: [] }),
    ns: async (field, now) => field.calc(now),
  });
  const values = { ...saved };
  const invalid = new Set();
  const check = (field, value, now) => [
    ...(field.max && !isEmpty(value) && value > now[field.max] ? [{ resultType: 'error', message: 'max' }] : []),
    ...(field.isRequired && isEmpty(value) ? [{ resultType: 'error', message: 'required' }] : []),
  ];
  const formFields = fields.map((field) => ({
    type: 'obs', ...field,
    validators: [{ type: 'check' }, { type: 'unknown' }],
    meta: { groupId: field.group, initialValue: { omrsObject: saved[field.id] === undefined ? null : { uuid: `saved-${field.id}`, value: saved[field.id] } } },
  }));
  const find = (id) => formFields.find((field) => field.id === id);
  // The adapter of the library, with the rule for edits of the reopened-rows patch.
  const transformFieldValue = (field, value) => {
    const old = field.meta.initialValue.omrsObject;
    field.meta.submission = { ...field.meta.submission, newValue: null, voidedValue: null };
    if (isEmpty(value)) {
      if (old) field.meta.submission.voidedValue = { uuid: old.uuid, voided: true };
    } else if (!old || old.value !== value) {
      field.meta.submission.newValue = { ...(old && { uuid: old.uuid }), value };
    }
  };
  const context = {
    formFields, deletedFields: [], sessionMode: Object.keys(saved).length ? 'edit' : 'enter',
    formFieldAdapters: { obs: { transformFieldValue } },
    formFieldValidators: { check: { validate: (field, value, config) => check(field, value, config.values) } },
    methods: { getValues: () => ({ ...values }), setValue: (id, value) => { values[id] = value; } },
    addInvalidField: (field) => invalid.add(field.id), removeInvalidField: (id) => invalid.delete(id), updateFormField: () => {},
  };
  for (const group of formFields.filter((field) => field.type === 'obsGroup')) {
    group.questions = formFields.filter((field) => field.group === group.id).map((field) => ({ ...field, meta: { ...field.meta } }));
  }
  return {
    context, find, invalid,
    enter: (id, value) => {
      values[id] = value;
      nR({ M: find(id), D: context.formFieldAdapters.obs, u: context, m: formFields, t: [], s: context.methods.getValues, A: context.removeInvalidField, a: () => {}, _: context.addInvalidField, l: () => {}, w: () => {} })(value);
    },
    calculate: async (id) => {
      nT({ fieldDependents: [id] }, { ...values }, context);
      await new Promise(setImmediate);
    },
    /** false when the save is refused, or what is sent for each field. A group sends its own copy. */
    save: () => {
      if (!fG(context)) return false;
      const sent = {};
      const add = ({ id, meta: { submission } }) => {
        const value = submission?.newValue ?? submission?.voidedValue;
        if (value) sent[id] = value;
      };
      formFields.filter((field) => !field.group && !field.isHidden).forEach((field) => (field.questions ?? [field]).forEach(add));
      context.deletedFields.forEach((field) => (field.questions ?? [field]).forEach(add));
      return sent;
    },
  };
}
const fields = [{ id: 'limit' }, { id: 'dose', max: 'limit' }];

test('a value refused when entered is sent when another field makes it valid', () => {
  const run = (source) => {
    const { enter, save, invalid } = form(source, fields);
    enter('limit', 3);
    enter('dose', 2);
    enter('dose', 5);
    enter('limit', 9);
    return [save(), [...invalid]];
  };
  assert.deepEqual(run(bundle), [{ limit: { value: 9 }, dose: { value: 2 } }, ['dose']]);
  assert.deepEqual(run(patched), [{ limit: { value: 9 }, dose: { value: 5 } }, []]);
});

test('a value refused by another field blocks the save, and is sent after that is corrected', () => {
  const { enter, save, find } = form(patched, fields);
  enter('limit', 9);
  enter('dose', 5);
  enter('limit', 3);
  assert.equal(save(), false);
  assert.equal(find('dose').meta.submission.errors[0].message, 'max');
  enter('limit', 6);
  assert.deepEqual(save(), { limit: { value: 6 }, dose: { value: 5 } });
  assert.deepEqual(find('dose').meta.submission.errors, []);
});

test('a calculated value is treated the same', async () => {
  const run = async (source) => {
    const { enter, calculate, save } = form(source, [{ id: 'limit' }, { id: 'dose', max: 'limit', calc: () => 5 }]);
    enter('limit', 3);
    await calculate('dose');
    enter('limit', 9);
    return save();
  };
  assert.deepEqual(await run(bundle), { limit: { value: 9 } });
  assert.deepEqual(await run(patched), { limit: { value: 9 }, dose: { value: 5 } });
});

test('a disabled field does not send a refused value or the one before it', () => {
  const run = (source, limit) => {
    const { enter, save, find } = form(source, fields);
    enter('limit', 4);
    enter('dose', 3);
    enter('dose', 5);
    find('dose').isDisabled = true;
    if (limit) enter('limit', limit);
    return save();
  };
  assert.deepEqual(run(bundle), { limit: { value: 4 }, dose: { value: 3 } });
  assert.equal(run(patched), false);
  assert.deepEqual(run(patched, 9), { limit: { value: 9 }, dose: { value: 5 } });
});

test('a disabled field with nothing to send is not checked', () => {
  const { enter, save, find } = form(patched, [{ id: 'limit' }, { id: 'dose', max: 'limit', isRequired: true }]);
  find('dose').isDisabled = true;
  assert.deepEqual(save(), {});
  find('dose').isDisabled = false;
  enter('dose', '');
  assert.equal(save(), false);
  find('dose').isDisabled = true;
  assert.deepEqual(save(), {});
});

test('a hidden field sends nothing and is not checked', () => {
  const { enter, save, find } = form(patched, fields);
  enter('limit', 3);
  enter('dose', 5);
  find('dose').isHidden = true;
  assert.deepEqual(save(), { limit: { value: 3 } });
  find('dose').isHidden = false;
  assert.equal(save(), false);
});

test('an edit changes, empties or leaves the saved answer', () => {
  const run = (...doses) => {
    const { enter, save } = form(patched, fields, { saved: { limit: 9, dose: 5 } });
    doses.forEach((dose) => enter('dose', dose));
    enter('limit', 20);
    return save().dose;
  };
  assert.equal(run(), undefined);
  assert.deepEqual(run(12), { uuid: 'saved-dose', value: 12 });
  assert.equal(run(12, 5), undefined);
  assert.deepEqual(run(12, ''), { uuid: 'saved-dose', voided: true });
});

test('the answers of a group come from the list of fields', () => {
  const run = (source) => {
    const { enter, save, find } = form(source, [{ id: 'row', type: 'obsGroup' }, { id: 'route', group: 'row' }, { id: 'date', group: 'row' }]);
    // A calculation that began before the answer puts the old copy of the group back.
    const old = find('row').questions.map((child) => ({ ...child, meta: { ...child.meta } }));
    enter('route', 'oral');
    find('row').questions = old;
    enter('date', '2099-01-05');
    return save();
  };
  assert.deepEqual(run(bundle), { date: { value: '2099-01-05' } });
  assert.deepEqual(run(patched), { route: { value: 'oral' }, date: { value: '2099-01-05' } });
});

test('a new row that is removed is not sent or checked, and a removed saved row is still voided', () => {
  const run = (source) => {
    const { enter, save, find, context } = form(source, [
      { id: 'limit' }, { id: 'row', type: 'obsGroup' }, { id: 'dose', group: 'row' }, { id: 'note', group: 'row', isRequired: true },
    ]);
    enter('dose', 5);
    enter('note', 'x');
    context.deletedFields.push(find('row'));
    context.formFields.splice(1, 1);
    const kept = save();
    context.methods.setValue('note', undefined);
    return [kept, save()];
  };
  assert.deepEqual(run(bundle), [{ dose: { value: 5 }, note: { value: 'x' } }, false]);
  assert.deepEqual(run(patched), [{}, {}]);

  const { save, context } = form(patched, [{ id: 'limit' }]);
  context.deletedFields.push({ id: 'saved', meta: { initialValue: { omrsObject: { uuid: 'saved' } }, submission: { voidedValue: { uuid: 'saved', voided: true } } } });
  assert.deepEqual(save(), { saved: { uuid: 'saved', voided: true } });
});

test('a value nobody entered is not sent', () => {
  const { save, context } = form(patched, [{ id: 'visitDate' }]);
  context.methods.setValue('visitDate', '2026-12-31');
  assert.deepEqual(save(), {});
});

test('a second run and a drifted bundle fail closed', () => {
  const file = [['5708.js', bundle], ['main.js', bundle]];
  assert.equal(patchSources(new Map([...file, ['1.js', 'other']])).size, 2);
  assert.throws(() => patchSource('5708.js', patched), /already patched/);
  assert.throws(() => patchSources(new Map(file.slice(1))), /found 1/);
  for (const [part, label] of [[dependents, 'evaluateFieldDependents'], [renderer, 'onAfterChange'], [validate, 'validateForm']]) {
    assert.throws(() => patchSource('5708.js', bundle.replace(part, '')), new RegExp(`expected one ${label}, found 0`));
    assert.throws(() => patchSource('5708.js', bundle + part), new RegExp(`expected one ${label}, found 2`));
  }
  // The reopened-rows patch must have run.
  assert.throws(() => patchSource('5708.js', bundle.replace('&&!e.meta.repeat?.wasDeleted', '')), /expected one validateForm, found 0/);
});

test('the assembled app moves to a new directory and import-map entry', (t) => {
  const spa = fs.mkdtempSync(path.join(os.tmpdir(), 'spa-'));
  t.after(() => fs.rmSync(spa, { recursive: true, force: true }));
  t.mock.method(console, 'log', () => {});
  fs.mkdirSync(path.join(spa, fromDir));
  for (const name of ['5708.js', 'main.js']) {
    fs.writeFileSync(path.join(spa, fromDir, name), bundle);
  }
  const entry = (dir) => JSON.stringify({ imports: { '@openmrs/esm-form-engine-app': `./${dir}/app.js` } });
  fs.writeFileSync(path.join(spa, 'importmap.json'), entry(fromDir));

  main(spa);

  assert.equal(fs.existsSync(path.join(spa, fromDir)), false);
  assert.equal(fs.readFileSync(path.join(spa, toDir, '5708.js'), 'utf8').includes(lock), true);
  assert.equal(fs.readFileSync(path.join(spa, 'importmap.json'), 'utf8'), entry(toDir));
  assert.throws(() => main(spa), /check the pinned version and the patch order/);
});

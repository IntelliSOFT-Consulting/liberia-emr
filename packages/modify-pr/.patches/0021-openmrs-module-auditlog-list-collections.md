# 0021 openmrs-module-auditlog: a record with a List can be changed

| Field | |
| --- | --- |
| Upstream repo | `openmrs/openmrs-module-auditlog` |
| Upstream PR | **TODO: open it.** The patch holds the fix and a unit test. Master (`912c6fa`) has the same code |
| Component version patched | commit `63579af5850b53748a0db2b3febbcd1b81228aa6` (`source.auditlog.commit` in `distribution/distro.properties`), built as `1.2.0.1-63579af` |
| Why not configuration | The cast is compiled in. Configuration could only leave the class out of the audit log, and allergies have to be in it |
| Removal condition | The fix is in the pinned upstream commit or in a release: delete the patch and this sidecar |
| Owner | LE-690 assignee |

The patch body lives at
[`distribution/backend/patches/auditlog/0001-previous-items-of-a-list.patch`](../../../distribution/backend/patches/auditlog/0001-previous-items-of-a-list.patch).
The auditlog stage of the backend image applies it, and fails if it no longer applies.

What it fixes: correcting an allergy in the chart answered 500, and nothing was saved.

- `HibernateAuditLogInterceptor.onCollectionUpdate` casts Hibernate's stored snapshot of the changed
  collection to `Map`. For a Set it is one. For a List it is an `ArrayList`, so the save fails while it is
  flushed.
- `Allergy.reactions` is a List. REST empties and refills it whenever the request names `reactions`, and the
  allergy form always sends them. So every correction failed, also one of the comment or the severity alone.
  Adding and removing an entry do not change a stored List, and worked.
- With the fix, the entry for the allergy holds the previous and the new reactions.

Other Lists that the pinned modules map, and that take the same path when they are changed: the orders of an
order group, the members of an order set, the line items of a bill, the prices of a billable service, the
rules of a billing exemption, and the rooms of a queue. Only allergies were tested.

Checked with core 2.8.8 and webservices.rest 3.5.0 in an embedded Tomcat, with one Hibernate session for each
request and each service call in its own transaction. Without the interceptor's audit every edit answered 200.
With it, each edit that names reactions answered 500. With the patch, all answer 200. `RoleWorkflows.cy.ts`
repeats the correction on every CI run.

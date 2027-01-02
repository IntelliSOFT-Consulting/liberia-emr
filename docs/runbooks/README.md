# Runbooks

Operational procedures for the MOH ICT Unit. Written to be followed by someone who did not
build the system — that is the handover test, and a runbook that assumes project knowledge
fails it.

| Runbook | Purpose |
| --- | --- |
| [local-development.md](local-development.md) | Run and iterate on the stack on your own machine |
| [deploy.md](deploy.md) | Deploy or upgrade a facility or central instance |
| [demo-stack.md](demo-stack.md) | Deploy a training instance with demo data — never on production |
| [second-step.md](second-step.md) | Turn on a code after the password, help a user who lost the phone, and the way back for the only administrator — ⚠ not yet rehearsed |
| [backup-restore.md](backup-restore.md) | Backup schedule, encryption, restore procedure |
| [disaster-recovery.md](disaster-recovery.md) | Rebuild a facility after total loss |
| [go-live.md](go-live.md) | Go-live checklist and cutover |
| [sync-operations.md](sync-operations.md) | Enrol facilities, rotate certificates and keys, handle sync alerts |
| [binlog-credentials.md](binlog-credentials.md) | Rotate the database passwords a facility's first boot wrote to its binlog, then purge those binlogs — ⚠ SQL rehearsed on a throwaway database only |
| [audit-log.md](audit-log.md) | Give the ICT Unit access to the audit log, find and read who changed what, export CSV, and what the log does not record — ⚠ rehearsed on local throwaway stacks and in CI only |
| [module-check.md](module-check.md) | Act on the alert that the `liberiaemr` module or its filters are not running — ⚠ not yet rehearsed |
| [gateway-addresses.md](gateway-addresses.md) | The addresses that the gateway passes on, administration without the older pages, and what to do when an address is missing — ⚠ sections 3 and 4 not yet rehearsed |
| [mfl-sync.md](mfl-sync.md) | Provision the MFL account, run the first facility-list sync at central, read runs, rotate credentials — ⚠ not yet rehearsed against the live MFL |
| [sms-gateway.md](sms-gateway.md) | Choose an SMS provider, set up its account, send a test message, turn appointment reminders on, switch it off, add a provider without code — ⚠ not yet rehearsed |
| [jira-automation.md](jira-automation.md) | Jira Automation rules that move LE issues from branch, PR and dev deploy |
| [dak-to-iniz.md](dak-to-iniz.md) | Turn a DAK data dictionary row into loaded metadata — ⚠ not yet rehearsed |
| [release-module.md](release-module.md) | Cut and publish a `liberiaemr` module version to Repsy |
| [reporting-etl.md](reporting-etl.md) | Operate the reporting ETL: settings, database flags and grants, run status and errors, full rebuilds, facility versus central, core upgrades, adding an indicator — ⚠ rehearsed on local throwaway stacks only |
| [reporting-etl-existing-database.md](reporting-etl-existing-database.md) | Turn on the reporting ETL on a database created before it — ⚠ not yet rehearsed |

Every runbook must have been **rehearsed** before go-live. An untested restore procedure is
a document, not a capability. Eleven procedures here have not been executed end to end, and each
says so at the top: `dak-to-iniz.md`, because the DAK itself is not in this repository;
`audit-log.md`, run on a local throwaway demo stack and by CI's E2E suite but not on a live
facility, at central, or against a production-sized log;
the enrolment, rotation, upgrade and account sections of `sync-operations.md`, which wait for
MOH-issued material; `mfl-sync.md`, which CI exercises only against a stub MFL;
`sms-gateway.md`, tested only against stand-ins of the providers;
`second-step.md`, whose steps run in CI but have not been tried on a server;
`module-check.md`, whose check runs in CI but whose steps have not been tried on a server;
`gateway-addresses.md`, whose list is tested in CI but whose steps have not been tried on a server;
`binlog-credentials.md`, whose SQL was rehearsed on a throwaway database but not with a live
sender; `reporting-etl-existing-database.md`, which has not yet met a database from before
the ETL; and `reporting-etl.md`, whose commands were run on local throwaway facility and
central stacks (the facility check also runs in CI) but not on a live facility or the central
server.

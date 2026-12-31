# Runbook: the module check

For the administrator of a facility server or the central server, and the MOH ICT Unit.

Every minute, a health check confirms that the `liberiaemr` module and its filters are running. When
they are not, it tells you. This page says what to do then.

**Rehearsal status:** the check itself is tested in CI, also against a running server. The steps in
section 2 have not been tried on a server yet.

## 1. How you are told

| Where | What you see |
| --- | --- |
| Email or webhook (`ALERT_*` in the env file) | `LiberiaEmrModuleNotRunning`, about five minutes after the module stops answering. It is sent again every 4 hours, and once more when it is over |
| `docker compose ps module-check` | `unhealthy` |
| `docker compose logs module-check` | A line that starts with `ERROR:` |

**A facility without the `sync` profile sends no email or webhook.** There, look at the last two each day.

A server that is starting does not raise the alert, however long it takes.

`LiberiaEmrModuleCheckBlind` is a different alert: there is no result. See section 3.

## 2. When the module or its filters are not running

**Act on this at once, at any hour.** The check changes nothing by itself: it never restarts or stops the
server.

One exception: after a rollback to a release from before this check, there is no `OK` to give. Stop the check
with `dc stop module-check`, and start it again with the next upgrade.

In the commands, `dc` stands for this, in the directory of the stack:

```bash
# facility: distribution/compose/facility; add --profile sync if it syncs
dc() { docker compose --env-file ../../env/facility.env "$@"; }
# central: distribution/compose/central
dc() { docker compose --env-file ../../env/central.env "$@"; }
```

1. **See that it is still so.** `dc logs --tail 5 module-check`. If the last line starts with `OK:`, it is
   over. Go to step 6.
2. **Tell the ICT Unit's lead and the person in charge of the facility.** The steps below include a restart.
   The system cannot be used while it starts, which usually takes 9 to 45 minutes, so the facility needs its
   paper forms ready. They decide together when it is done, and how work goes on until then.
3. **Keep the log.** `dc logs --no-color --since 48h backend > backend-$(date +%F).log`. It can hold patient
   data: keep it on an MOH device, and delete it when the matter is closed.
4. **See that every module is started.** With an account that may manage modules (you are asked for its
   password):

   ```bash
   dc exec backend curl -s -u <user> \
     'http://localhost:8080/openmrs/ws/rest/v1/module?limit=100&v=custom:(uuid,started)'
   ```

   Start each one that shows `"started":false`, and `liberiaemr` last. The value of `uuid` is its name:

   ```bash
   dc exec backend curl -s -u <user> -H 'Content-Type: application/json' \
     -d '{"action":"start","modules":["<uuid>"]}' http://localhost:8080/openmrs/ws/rest/v1/moduleaction
   ```

   The server can pause for some minutes after each. If one does not start, or there is no list, go on with
   step 5 and tell support.
5. **Restart OpenMRS, also when step 4 found nothing to start.** `dc restart backend`, then
   `dc restart gateway`. Wait until `dc ps backend` says `healthy`.
6. **Confirm.** Within two minutes `dc logs --tail 5 module-check` ends with
   `OK: the liberiaemr module and its filters are running`. Sign in and open a chart.
7. **Write it down:** when it began and ended (the times in the `module-check` log are UTC, which is also
   Liberian time), what you did, and who worked on the server that day. Send it to the ICT Unit's lead.

**If step 6 still shows no `OK` after the restart**, call support with the log of step 3. Do not
reinstall, and do not restore a backup: this is not a problem of the data.

## 3. When the check has no result

`LiberiaEmrModuleCheckBlind` says that nobody would be told. Look at `dc ps`:

| You see | Do |
| --- | --- |
| `module-check` is missing or keeps restarting | `dc up -d --no-deps --force-recreate module-check`, then read its log |
| Its log ends with `waiting: the server is not ready` | The server itself has not been ready for over two hours. Read `dc logs --tail 100 backend` |

## 4. Test that the alert reaches you

Before go-live, and after each change to the `ALERT_*` settings. This does not touch OpenMRS:

```bash
dc stop module-check      # wait 20 minutes for LiberiaEmrModuleCheckBlind
dc start module-check     # a message follows that it is over
```

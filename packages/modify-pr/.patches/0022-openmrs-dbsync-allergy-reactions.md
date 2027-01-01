# 0022 openmrs-dbsync: sync the reactions of an allergy

| Field | |
| --- | --- |
| Upstream repo | `mekomsolutions/openmrs-dbsync` |
| Upstream PR | TODO: open from the patch body, leaving out our patch 0001. See *Proposal* below |
| Component version patched | `4.0.0` (`sync.dbsync` in `distribution/distro.properties`) |
| Why not configuration | dbsync has no entity for `allergy_reaction`. Naming the table in `eip.watchedTables` alone fails every event |
| Removal condition | The first dbsync release with an `ALLERGY_REACTION` entity. See *When upstream has it* |
| Owner | LE-706 |

The patch body is
[`distribution/sync/patches/0002-sync-allergy-reactions.patch`](../../../distribution/sync/patches/0002-sync-allergy-reactions.patch),
applied after `0001` by `distribution/sync/Dockerfile`. Its header says what differs from the other tables.
What each case does at central is in
[sync-entity-coverage.md](../../../docs/architecture/sync-entity-coverage.md) section 4.2.

It needs both images: the sender sends the table and the receiver applies it. Central is upgraded first, as always.

## Proposal

> **Sync allergy_reaction.** dbsync syncs `allergy` and not `allergy_reaction`, so the receiver has allergies
> without their reactions. This adds the entity, model, services, hash table and default watched table, following
> `allergy`. The table has no audit or void columns, so the entity extends `BaseEntity` directly. OpenMRS deletes
> the row when a reaction is removed, which the delete events cover.

Upstream may prefer another author and id for the change set. If it does, see below.

## When upstream has it

Delete the patch and this file, and bump `sync.dbsync`. Compare three names first, because they are stored in the
receiver's management database or wait in its queues: the hash table `allergy_reaction_hash`, its columns, and the
model class `AllergyReactionModel`. Our change set is skipped or recorded under author `intellisoft`, and upstream's
should have the usual check for an existing table.

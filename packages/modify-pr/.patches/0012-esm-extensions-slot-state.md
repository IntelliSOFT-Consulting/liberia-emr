# Patch sidecar — esm-extensions slot state

| Field | Value |
| --- | --- |
| Upstream repo | `openmrs/openmrs-esm-core` (`packages/framework/esm-extensions`) |
| Upstream PR | None needed. `@openmrs/esm-react-utils` `11.0.0` registers a slot again when its name changes, and no longer writes the slot state to the store. |
| Component version patched | `@openmrs/esm-extensions` `10.0.0`, compiled into the app shell (`spa.core` in `distribution/distro.properties`) |
| Why not configuration | The error is in how the framework stores a slot. No configuration key controls it. |
| Removal condition | Move `spa.core` to `11.0.0` or later. The patch stops the build on any other version. Then delete this file, `distribution/frontend/patch-extension-slot-state.cjs`, its test, and the `COPY` + `RUN` lines in `distribution/frontend/Dockerfile`. |
| Owner | TODO |

## What goes wrong (LE-635)

1. `useExtensionSlot` registers a slot once, when it mounts. If the slot's name changes later, it only calls `updateExtensionSlotState` with the new name.
2. For a name that was never registered, that function stores `{ state }`, with no `attachedIds`.
3. Every later change of the session, the configuration or the slots computes the extensions of every slot, spreads `attachedIds`, and throws `undefined is not iterable`. The session code reports it as `Failed to fetch new session information`.

The home app names its slot after the active dashboard. When a user is logged out while on the home page, no dashboard is left and the name becomes `undefined`. The errors then stop the page from moving to the login page.

## What the patch does

A name with no entry starts from `createNewExtensionSlotInfo(slotName)`, the same empty entry that `registerExtensionSlot` creates. Slots that already have an entry are unchanged.

## Build safety

- The patch checks the package version, and the anchor must occur exactly once. Otherwise the build fails before any write.
- It runs before `openmrs build`, so the app shell file gets a new content hash and browsers do not use a cached one.

/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.allergycheck;

import java.util.Collection;
import java.util.Date;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Reasons that were given and whose prescription is not saved yet. The order basket of the pinned app sends a fixed set of
 * fields, so the reason goes ahead of the prescription, and the save finds it here by user, client and medicine. It holds
 * for an hour and for one save. After a restart the user is asked again.
 */
final class KeptReasons {
	static final long HOLDS_FOR = 60 * 60 * 1000L;

	static final class Kept {
		final String text;
		/** The allergies that the user saw. One that is recorded later is asked about again. */
		final Set<String> allergies;
		final long since;

		Kept(String text, Collection<String> allergies, long since) {
			this.text = text;
			this.allergies = new HashSet<String>(allergies);
			this.since = since;
		}
	}

	private final Map<String, Kept> kept = new ConcurrentHashMap<String, Kept>();

	private static String key(Integer user, String patient, String medicine) { return user + "/" + patient + "/" + medicine; }

	void keep(Integer user, String patient, String medicine, String text, Collection<String> allergies, Date now) {
		kept.values().removeIf(one -> now.getTime() - one.since > HOLDS_FOR);
		kept.put(key(user, patient, medicine), new Kept(text, allergies, now.getTime()));
	}

	/** The reason if it covers these allergies, or null. */
	Kept find(Integer user, String patient, String medicine, Collection<String> allergies, Date now) {
		Kept found = kept.get(key(user, patient, medicine));
		return found == null || now.getTime() - found.since > HOLDS_FOR || !found.allergies.containsAll(allergies) ? null : found;
	}

	/** When the prescription is really saved. A basket that fails as a whole keeps its reasons. */
	void usedBy(Integer user, String patient, String medicine, Kept used) {
		String key = key(user, patient, medicine);
		if (!TransactionSynchronizationManager.isSynchronizationActive()) {
			kept.remove(key, used);
			return;
		}
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() { kept.remove(key, used); }
		});
	}
}

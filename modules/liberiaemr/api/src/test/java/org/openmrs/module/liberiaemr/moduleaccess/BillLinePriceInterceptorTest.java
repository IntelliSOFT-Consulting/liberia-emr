/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.moduleaccess;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;
import org.openmrs.Concept;
import org.openmrs.OpenmrsObject;
import org.openmrs.api.APIException;
import org.openmrs.module.billing.api.model.BillLineItem;

public class BillLinePriceInterceptorTest {

	private static final String[] NAMES = { "price", "quantity", "billableService", "item", "status" };

	/** Any object with an id serves as the service or the stock item. */
	private static final OpenmrsObject CONSULTATION = new Concept(1);

	private static final OpenmrsObject TABLET = new Concept(2);

	private final BillLinePriceInterceptor interceptor = new BillLinePriceInterceptor() {

		@Override
		protected List<BigDecimal> prices(String column, Integer id) {
			if (column.equals("service_id") && id == 1) { return Arrays.asList(new BigDecimal("50.00"), new BigDecimal("40.00")); }
			if (column.equals("item_id") && id == 2) { return Collections.singletonList(new BigDecimal("5.50")); }
			return Collections.emptyList();
		}
	};

	private static Object[] line(String price, Integer quantity, OpenmrsObject service, OpenmrsObject item) {
		return new Object[] { price == null ? null : new BigDecimal(price), quantity, service, item, "PENDING" };
	}

	private void save(Object[] state) { interceptor.onSave(new BillLineItem(), null, state, NAMES, null); }

	private void update(Object[] before, Object[] after) {
		interceptor.onFlushDirty(new BillLineItem(), 1, after, before, NAMES, null);
	}

	private void refused(String message, Object[] state) {
		assertEquals(message, assertThrows(APIException.class, () -> save(state)).getMessage().split(" ")[1]);
	}

	@Test public void aListedPriceIsSaved() {
		save(line("50", 1, CONSULTATION, null));
		save(line("40.0", 2, CONSULTATION, null));
		save(line("5.5", 10, null, TABLET));
	}

	@Test public void anyOtherPriceIsRefused() {
		for (String price : new String[] { "1", "0", "-50", "50.01", null }) { refused("price", line(price, 1, CONSULTATION, null)); }
		refused("price", line("50", 1, null, TABLET));
	}

	@Test public void aLineWithBothMustMatchBoth() { refused("price", line("5.5", 1, CONSULTATION, TABLET)); }

	@Test public void aLineWithNeitherIsRefused() { refused("bill", line("50", 1, null, null)); }

	@Test public void theQuantityIsAtLeastOne() {
		for (Integer quantity : new Integer[] { 0, -1, null }) { refused("quantity", line("50", quantity, CONSULTATION, null)); }
		assertThrows(APIException.class,
		    () -> update(line("50", 1, CONSULTATION, null), line("50", 0, CONSULTATION, null)));
	}

	@Test public void aSavedLineCannotChangeToAnotherPriceOrService() {
		Object[] saved = line("50", 1, CONSULTATION, null);
		update(saved, line("40", 1, CONSULTATION, null));
		assertThrows(APIException.class, () -> update(saved, line("1", 1, CONSULTATION, null)));
		assertThrows(APIException.class, () -> update(saved, line("50", 1, new Concept(9), null)));
	}

	@Test public void aSavedLineKeepsItsPriceAfterThePriceListChanges() {
		update(line("30", 1, CONSULTATION, null), line("30.00", 1, CONSULTATION, null));
		update(line("30", 1, CONSULTATION, null), line("30", 3, CONSULTATION, null));
	}

	@Test public void otherRecordsAreNotChecked() {
		interceptor.onSave(new Object(), null, line("1", 0, null, null), NAMES, null);
	}

	@Test public void aRenamedPropertyFailsInsteadOfPassing() {
		assertThrows(IllegalStateException.class,
		    () -> interceptor.onSave(new BillLineItem(), null, new Object[] { 1 }, new String[] { "quantity" }, null));
	}
}

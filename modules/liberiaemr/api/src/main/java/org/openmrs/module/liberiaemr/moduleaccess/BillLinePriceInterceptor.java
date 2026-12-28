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

import java.io.Serializable;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import org.hibernate.EmptyInterceptor;
import org.hibernate.SessionFactory;
import org.hibernate.type.Type;
import org.openmrs.OpenmrsObject;
import org.openmrs.api.APIException;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.Daemon;
import org.springframework.stereotype.Component;

/**
 * A bill line takes its price from the price list: one of the current prices of its service or stock
 * item, and a quantity of at least one.
 * <p>
 * The check is on the database write, so it is the same for every service and request. A line that is
 * already saved keeps its price after the price list changes. Daemon threads make the bills
 * for orders, with prices the billing module works out itself, and are allowed.
 */
@Component("liberiaemrBillLinePriceInterceptor")
public class BillLinePriceInterceptor extends EmptyInterceptor {

	private static final long serialVersionUID = 1L;

	/** By name, because the billing module is optional and this class must load without it. */
	private static final String BILL_LINE = "org.openmrs.module.billing.api.model.BillLineItem";

	@Override
	public boolean onSave(Object entity, Serializable id, Object[] state, String[] propertyNames, Type[] types) {
		if (isBillLine(entity) && !Daemon.isDaemonThread()) {
			checkQuantity(state, propertyNames);
			checkPrice(state, propertyNames);
		}
		return false;
	}

	@Override
	public boolean onFlushDirty(Object entity, Serializable id, Object[] currentState, Object[] previousState,
	        String[] propertyNames, Type[] types) {
		if (isBillLine(entity) && !Daemon.isDaemonThread()) {
			if (changed(currentState, previousState, propertyNames, "quantity")) { checkQuantity(currentState, propertyNames); }
			if (changed(currentState, previousState, propertyNames, "price", "billableService", "item")) {
				checkPrice(currentState, propertyNames);
			}
		}
		return false;
	}

	/** The current prices of a service or stock item. Replaced in tests. */
	protected List<BigDecimal> prices(String column, Integer id) {
		List<BigDecimal> prices = new ArrayList<>();
		// Plain SQL on the session's connection: a Hibernate query here would flush the session again.
		Context.getRegisteredComponent("sessionFactory", SessionFactory.class).getCurrentSession().doWork(connection -> {
			String sql = "select price from cashier_item_price where retired = ? and " + column + " = ?";
			try (PreparedStatement statement = connection.prepareStatement(sql)) {
				statement.setBoolean(1, false);
				statement.setInt(2, id);
				try (ResultSet rows = statement.executeQuery()) {
					while (rows.next()) { prices.add(rows.getBigDecimal(1)); }
				}
			}
		});
		return prices;
	}

	private static void checkQuantity(Object[] state, String[] names) {
		Integer quantity = (Integer) value(state, names, "quantity");
		if (quantity == null || quantity < 1) { throw new APIException("The quantity on a bill must be at least 1"); }
	}

	private void checkPrice(Object[] state, String[] names) {
		BigDecimal price = (BigDecimal) value(state, names, "price");
		OpenmrsObject service = (OpenmrsObject) value(state, names, "billableService");
		OpenmrsObject item = (OpenmrsObject) value(state, names, "item");
		if (service == null && item == null) { throw new APIException("A bill line needs a service or an item"); }
		if (service != null) { requireListed(price, prices("service_id", service.getId())); }
		if (item != null) { requireListed(price, prices("item_id", item.getId())); }
	}

	private static void requireListed(BigDecimal price, List<BigDecimal> listed) {
		if (price == null || listed.stream().noneMatch(one -> one.compareTo(price) == 0)) {
			throw new APIException("The price on the bill is not in the price list. Reload the page and add the item again");
		}
	}

	private static boolean isBillLine(Object entity) {
		for (Class<?> type = entity == null ? null : entity.getClass(); type != null; type = type.getSuperclass()) {
			if (BILL_LINE.equals(type.getName())) { return true; }
		}
		return false;
	}

	private static boolean changed(Object[] current, Object[] previous, String[] names, String... checked) {
		return previous == null || Arrays.stream(checked)
		        .anyMatch(name -> !same(value(current, names, name), value(previous, names, name)));
	}

	private static boolean same(Object current, Object previous) {
		if (current instanceof BigDecimal && previous instanceof BigDecimal) {
			return ((BigDecimal) current).compareTo((BigDecimal) previous) == 0;
		}
		return Objects.equals(current, previous);
	}

	/** Fails when the billing module no longer has the property, so that a renamed one cannot end the check silently. */
	private static Object value(Object[] state, String[] names, String name) {
		int index = Arrays.asList(names).indexOf(name);
		if (index < 0) { throw new IllegalStateException(BILL_LINE + " has no property " + name); }
		return state[index];
	}
}

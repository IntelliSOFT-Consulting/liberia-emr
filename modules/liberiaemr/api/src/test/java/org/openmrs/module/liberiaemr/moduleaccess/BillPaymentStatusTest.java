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

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

/** The status of a bill after one of its payments is cancelled (LE-693). */
public class BillPaymentStatusTest {

	@Test public void aPaidBillWaitsForPaymentAgain() {
		TestBill bill = new TestBill(Status.PAID, "50.00", new Cancellable("50.00", true));
		BillPaymentStatus.reopen(bill);
		assertEquals(Status.POSTED, bill.getStatus());
		assertEquals(Status.PENDING, bill.lineItems.get(0).getStatus());
		assertEquals("a refunded line keeps its status", Status.REFUNDED, bill.lineItems.get(1).getStatus());
	}

	@Test public void otherBillsKeepTheirStatus() {
		for (TestBill bill : new TestBill[] {
		        // Paid again after the cancellation.
		        new TestBill(Status.PAID, "50.00", new Cancellable("50.00", true), new Cancellable("50.0", false)),
		        // Nothing was cancelled: an approved discount that was withdrawn is not decided here.
		        new TestBill(Status.PAID, "50.00", new Cancellable("20.00", false)),
		        new TestBill(Status.REFUNDED, "50.00", new Cancellable("50.00", true)),
		        new TestBill(Status.ADJUSTED, "50.00", new Cancellable("50.00", true)),
		        new TestBill(Status.PAID, "0.00") }) {
			Status before = bill.getStatus();
			BillPaymentStatus.reopen(bill);
			assertEquals(before, bill.getStatus());
			assertEquals(Status.PAID, bill.lineItems.get(0).getStatus());
		}
	}

	public enum Status { PENDING, POSTED, PAID, ADJUSTED, REFUNDED }

	/** The properties of billing 2.3.0's Bill that are used. */
	public static class TestBill extends TestLine {
		final List<Cancellable> payments;
		final List<TestLine> lineItems = Arrays.asList(new TestLine(Status.PAID), new TestLine(Status.REFUNDED));
		final BigDecimal due;

		TestBill(Status status, String due, Cancellable... payments) {
			super(status);
			this.due = new BigDecimal(due);
			this.payments = Arrays.asList(payments);
		}

		public List<Cancellable> getPayments() { return payments; }

		public List<TestLine> getLineItems() { return lineItems; }

		public BigDecimal getAmountAfterDiscount() { return due; }

		public BigDecimal getTotalPayments() {
			return payments.stream().filter(one -> !one.voided).map(one -> one.amount).reduce(BigDecimal.ZERO, BigDecimal::add);
		}
	}

	public static class TestLine {
		private Status status;

		TestLine(Status status) { this.status = status; }

		public Status getStatus() { return status; }

		public void setStatus(Status status) { this.status = status; }
	}

	public static class Cancellable {
		final BigDecimal amount;
		final boolean voided;

		Cancellable(String amount, boolean voided) {
			this.amount = new BigDecimal(amount);
			this.voided = voided;
		}

		public Boolean getVoided() { return voided; }
	}
}

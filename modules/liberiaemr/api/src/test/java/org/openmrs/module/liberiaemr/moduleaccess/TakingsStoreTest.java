package org.openmrs.module.liberiaemr.moduleaccess;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.GlobalProperty;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.api.context.Context;
import org.openmrs.api.db.hibernate.DbSessionFactory;
import org.openmrs.module.liberiaemr.takings.TakingsCsv;
import org.openmrs.module.liberiaemr.takings.TakingsStore;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;

/**
 * The takings of a day (LE-34), for users holding the privileges in the real role CSV. The tables have the
 * columns of billing 2.3.0's liquibase.xml that the report reads. Nothing here has a client's name.
 */
public class TakingsStoreTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Module-access-password1";
	private static final LocalDate DAY = LocalDate.of(2026, 12, 30);
	private static final int CASH = 1;
	private static final int MOBILE = 2;
	private DbSessionFactory sessions;
	private TakingsStore store;
	private Map<String, String[]> rows;
	private int nextPayment = 1;
	private User mary;
	private User john;
	private User head;

	@Before public void tables() throws Exception {
		sessions = Context.getRegisteredComponent("dbSessionFactory", DbSessionFactory.class);
		store = Context.getRegisteredComponent("liberiaemr.TakingsStore", TakingsStore.class);
		rows = ModuleEntitlementsTest.roles();
		// Before any user is made: H2 commits when a table is created.
		String audit = " creator INT, date_created TIMESTAMP, changed_by INT, date_changed TIMESTAMP, uuid CHAR(38)";
		String voids = " voided BOOLEAN DEFAULT FALSE NOT NULL, voided_by INT, date_voided TIMESTAMP, void_reason VARCHAR(255),";
		sql("CREATE TABLE IF NOT EXISTS cashier_cash_point (cash_point_id INT PRIMARY KEY, name VARCHAR(255), location_id INT, retired BOOLEAN)");
		sql("CREATE TABLE IF NOT EXISTS cashier_payment_mode (payment_mode_id INT PRIMARY KEY, name VARCHAR(255), retired BOOLEAN)");
		sql("CREATE TABLE IF NOT EXISTS cashier_bill (bill_id INT PRIMARY KEY, receipt_number VARCHAR(255), provider_id INT,"
		        + " patient_id INT, cash_point_id INT, adjusted_bill_id INT, status VARCHAR(20)," + voids + audit + ")");
		sql("CREATE TABLE IF NOT EXISTS cashier_bill_payment (bill_payment_id INT PRIMARY KEY, bill_id INT, payment_mode_id INT,"
		        + " amount DECIMAL(10,2), amount_tendered DECIMAL(10,2), provider_id INT," + voids + audit + ")");
		sql("CREATE TABLE IF NOT EXISTS cashier_payment_mode_attribute_type (payment_mode_attribute_type_id INT PRIMARY KEY,"
		        + " payment_mode_id INT, attribute_order INT, name VARCHAR(255))");
		sql("CREATE TABLE IF NOT EXISTS cashier_bill_payment_attribute (bill_payment_attribute_id INT PRIMARY KEY,"
		        + " bill_payment_id INT, payment_mode_attribute_type_id INT, value_reference CLOB)");
		sql("CREATE TABLE IF NOT EXISTS bill_refund (bill_refund_id INT PRIMARY KEY, bill_id INT, refund_amount DECIMAL(10,2),"
		        + " refund_status VARCHAR(20), completer_id INT, date_completed TIMESTAMP," + voids + audit + ")");
		for (String table : new String[] { "cashier_cash_point", "cashier_payment_mode", "cashier_bill", "cashier_bill_payment",
		        "cashier_payment_mode_attribute_type", "cashier_bill_payment_attribute", "bill_refund" }) {
			sql("DELETE FROM " + table);
		}
		sql("INSERT INTO cashier_cash_point VALUES (1, 'Test OPD Cash Point', 1, FALSE), (2, 'Old Cash Point', 1, TRUE)");
		sql("INSERT INTO cashier_payment_mode VALUES (1, 'Cash', FALSE), (2, 'Mobile Money', FALSE)");

		Role authenticated = Context.getUserService().getRole("Authenticated");
		authenticated.addPrivilege(privilege(PrivilegeConstants.GET_LOCATIONS));
		Context.getUserService().saveRole(authenticated);
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty("liberiaemr.facility.locationUuid",
		        Context.getLocationService().getLocation(1).getUuid()));
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty("billing.currencySymbol", "LRD"));
		mary = user("Mary", "Finance");
		john = user("John", "Finance");
		head = user("Head", "Facility in-charge");
		Context.flushSession();
	}

	/** Mary: 100 cash + 100 mobile money on one bill, 50 cash in part. John: 200 cash. The in-charge: 25 cash. */
	private void smallDay() {
		bill(1, "R-1", 1, "PAID");
		bill(2, "R-2", 1, "POSTED");
		bill(3, "R-3", 1, "PAID");
		pay(1, CASH, "100.00", mary, "2026-12-30 08:15:00");
		pay(1, MOBILE, "100.00", mary, "2026-12-30 08:16:00");
		pay(2, CASH, "50.00", mary, "2026-12-30 09:00:00");
		pay(3, CASH, "200.00", john, "2026-12-30 10:30:00");
		pay(3, CASH, "25.00", head, "2026-12-30 11:00:00");
	}

	// --- who sees what ----------------------------------------------------------------------------

	@Test public void aCashierReadsOnlyTheirOwn() {
		smallDay();
		signIn(mary);
		Map<String, Object> day = store.day(DAY, null);
		assertEquals("own", day.get("scope"));
		assertTotal(3, "250.00", day.get("total"));
		assertEquals(Arrays.asList("R-1", "R-1", "R-2"), values(day, "payments", "receiptNumber"));
		assertEquals(Collections.singletonList("Mary Cashier (" + mary.getUsername() + ")"), values(day, "cashiers", "name"));
		assertNothingOf(john, day);
		assertEquals("naming oneself is allowed", day.get("payments"), store.day(DAY, mary.getUuid()).get("payments"));
	}

	/** Refused with the same words whether the user named exists or not, and never answered with a wider or empty list. */
	@Test public void aCashierCannotAskForAnother() {
		smallDay();
		signIn(mary);
		String first = null;
		for (String asked : new String[] { john.getUuid(), head.getUuid(), "no-such-user", "", "%", mary.getUuid() + "," + john.getUuid(),
		        mary.getUuid() + "' OR '1'='1" }) {
			String message = assertThrows(asked, APIAuthenticationException.class, () -> store.day(DAY, asked)).getMessage();
			first = first == null ? message : first;
			assertEquals(asked, first, message);
		}
	}

	@Test public void theOwnScopeHoldsForVoidedPaymentsRefundsAndTheExport() {
		smallDay();
		pay(3, CASH, "70.00", john, "2026-12-30 12:00:00");
		voidPayment(last(), "2026-12-30 12:05:00");
		refund(1, "15.00", "COMPLETED", john, "2026-12-30 13:00:00");
		signIn(mary);
		Map<String, Object> day = store.day(DAY, null);
		assertTotal(0, "0.00", day.get("voidedTotal"));
		assertTotal(0, "0.00", day.get("refundedTotal"));
		assertNothingOf(john, day);
		assertEquals("the header and three payments", 4, TakingsCsv.of(day).split("\r\n").length);
		signIn(john);
		assertTotal(1, "70.00", store.day(DAY, null).get("voidedTotal"));
		assertTotal(1, "15.00", store.day(DAY, null).get("refundedTotal"));
	}

	@Test public void theFacilityInChargeReadsEveryCashierAndTheirOwnPaymentsToo() {
		smallDay();
		signIn(head);
		Map<String, Object> day = store.day(DAY, null);
		assertEquals("all", day.get("scope"));
		assertTotal(5, "475.00", day.get("total"));
		assertEquals(3, list(day, "cashiers").size());
		assertEquals(3, list(day, "byCashier").size());
		assertEquals(Arrays.asList("Cash", "Mobile Money"), values(day, "byMode", "mode"));
		assertEquals(Arrays.asList(new BigDecimal("375.00"), new BigDecimal("100.00")), values(day, "byMode", "amount"));

		Map<String, Object> one = store.day(DAY, john.getUuid());
		assertTotal(1, "200.00", one.get("total"));
		assertEquals("the others can still be chosen", 3, list(one, "cashiers").size());
		assertTotal(1, "25.00", store.day(DAY, head.getUuid()).get("total"));
		assertThrows(IllegalArgumentException.class, () -> store.day(DAY, "no-such-user"));
	}

	/** Every role in the file: all, own, or refused. */
	@Test public void eachRoleReadsWhatTheRoleFileSays() throws Exception {
		smallDay();
		Set<String> own = new HashSet<>();
		Set<String> all = new HashSet<>();
		for (String role : rows.keySet()) {
			// Inherits System Developer, which core lets through every check and which is not in this file.
			if ("Application: Has Super User Privileges".equals(role)) { continue; }
			User user = user("Role", role);
			Context.flushSession();
			signIn(user);
			try {
				("all".equals(store.day(DAY, null).get("scope")) ? all : own).add(role);
			}
			catch (APIAuthenticationException refused) { /* neither */ }
			Context.authenticate("admin", "test");
		}
		assertEquals(Collections.singleton("Facility in-charge"), all);
		assertEquals(new HashSet<>(Arrays.asList("Finance", "Systems Administrator")), own);
	}

	/** The privilege stands on its own, so that another role can be given it later. */
	@Test public void theSupervisorPrivilegeNeedsNoOther() throws Exception {
		smallDay();
		signIn(user("Reviewer", "Registrar", TakingsStore.ALL_PRIVILEGE));
		assertTotal(5, "475.00", store.day(DAY, null).get("total"));
	}

	/** A privilege lent to a call is not the user's own. */
	@Test public void aTemporaryPrivilegeWidensNothing() {
		smallDay();
		signIn(mary);
		Context.addProxyPrivilege(TakingsStore.ALL_PRIVILEGE);
		try {
			assertEquals("own", store.day(DAY, null).get("scope"));
		}
		finally {
			Context.removeProxyPrivilege(TakingsStore.ALL_PRIVILEGE);
		}
	}

	@Test public void nobodySignedInIsRefused() {
		Context.logout();
		assertThrows(APIAuthenticationException.class, () -> store.day(DAY, null));
	}

	// --- the figures ------------------------------------------------------------------------------

	@Test public void theGroupsAddUpToTheTotalAndTheTenderedAmountIsCounted() {
		smallDay();
		signIn(head);
		Map<String, Object> day = store.day(DAY, null);
		for (String part : new String[] { "groups", "byMode", "byCashier", "payments" }) {
			BigDecimal sum = BigDecimal.ZERO;
			for (Object amount : values(day, part, "amount")) { sum = sum.add((BigDecimal) amount); }
			assertEquals(part, new BigDecimal("475.00"), sum);
		}
		assertEquals("Mary cash, Mary mobile, John cash, in-charge cash", 4, list(day, "groups").size());
		assertEquals("LRD", day.get("currency"));
		assertEquals(Context.getLocationService().getLocation(1).getName(), day.get("facility"));
		assertEquals("2026-12-30 08:15", list(day, "payments").get(0).get("time"));
	}

	@Test public void aDayRunsFromMidnightToMidnightOnTheServer() {
		bill(1, "R-1", 1, "PAID");
		pay(1, CASH, "1.00", mary, "2026-12-29 23:59:59");
		pay(1, CASH, "2.00", mary, "2026-12-30 00:00:00");
		pay(1, CASH, "4.00", mary, "2026-12-30 23:59:59");
		pay(1, CASH, "8.00", mary, "2026-12-31 00:00:00");
		signIn(mary);
		assertTotal(1, "1.00", store.day(DAY.minusDays(1), null).get("total"));
		assertTotal(2, "6.00", store.day(DAY, null).get("total"));
		assertTotal(1, "8.00", store.day(DAY.plusDays(1), null).get("total"));
		assertEquals(LocalDate.now().toString(), store.day(DAY, null).get("today"));
	}

	@Test public void voidedPaymentsAndPaymentsOnAVoidedBillAreListedAndNotCounted() {
		smallDay();
		pay(2, CASH, "30.00", mary, "2026-12-30 14:00:00");
		// REST leaves date_voided empty and only the date of the last change is there.
		sql("UPDATE cashier_bill_payment SET voided = TRUE, date_changed = '2026-12-30 14:10:00' WHERE bill_payment_id = " + last());
		bill(4, "R-4", 1, "PAID");
		pay(4, CASH, "40.00", mary, "2026-12-30 15:00:00");
		sql("UPDATE cashier_bill SET voided = TRUE, date_voided = '2026-12-31 09:00:00' WHERE bill_id = 4");
		signIn(mary);
		Map<String, Object> day = store.day(DAY, null);
		assertTotal(3, "250.00", day.get("total"));
		assertTotal(2, "70.00", day.get("voidedTotal"));
		assertEquals(Arrays.asList("2026-12-30 14:10", "2026-12-31 09:00"), values(day, "voided", "voidedAt"));

		Map<String, Object> next = store.day(DAY.plusDays(1), null);
		assertTotal(0, "0.00", next.get("total"));
		assertEquals("voided today, taken yesterday", Collections.singletonList("2026-12-30 15:00"), values(next, "voided", "time"));
	}

	/** LE-693: the total drops, and the payment is still listed with who cancelled it and why. */
	@Test public void aCancelledPaymentLeavesTheTotalAndShowsWhoAndWhy() throws Exception {
		smallDay();
		sql("UPDATE cashier_bill_payment SET uuid = 'payment-3' WHERE bill_payment_id = 3");
		sql("UPDATE cashier_bill SET uuid = 'bill-2' WHERE bill_id = 2");
		signIn(head);
		assertTotal(5, "475.00", store.day(DAY, null).get("total"));
		Map<String, Object> listed = list(store.day(DAY, null), "payments").get(2);
		assertEquals("payment-3", listed.get("uuid"));
		assertEquals("bill-2", listed.get("bill"));
		sql("UPDATE cashier_bill_payment SET voided = TRUE, date_voided = '2026-12-30 09:30:00', void_reason = 'Entered twice',"
		        + " voided_by = " + head.getUserId() + " WHERE bill_payment_id = 3");
		for (User reader : new User[] { head, mary }) {
			signIn(reader);
			Map<String, Object> day = store.day(DAY, null);
			assertTotal(reader == head ? 4 : 2, reader == head ? "425.00" : "200.00", day.get("total"));
			assertTotal(1, "50.00", day.get("voidedTotal"));
			Map<String, Object> cancelled = list(day, "voided").get(0);
			assertEquals("Entered twice", cancelled.get("voidReason"));
			assertEquals("Head Cashier (" + head.getUsername() + ")", cancelled.get("voidedBy"));
			assertEquals("only the in-charge is offered the action", reader == head, day.get("mayCancel"));
			assertTrue(TakingsCsv.of(day).contains(",2026-12-30 09:30,,Head Cashier (" + head.getUsername() + "),Entered twice"));
		}
	}

	@Test public void onlyCompletedRefundsOfTheDayAreListedAndNoneIsTakenOff() {
		smallDay();
		refund(1, "20.00", "COMPLETED", head, "2026-12-30 16:00:00");
		refund(1, "21.00", "APPROVED", null, null);
		refund(1, "22.00", "COMPLETED", head, "2026-12-31 08:00:00");
		signIn(head);
		Map<String, Object> day = store.day(DAY, null);
		assertTotal(1, "20.00", day.get("refundedTotal"));
		assertTotal(5, "475.00", day.get("total"));
	}

	@Test public void aPaymentOnAnAdjustedBillIsCountedAndMarked() {
		bill(1, "R-1", 1, "ADJUSTED");
		bill(2, "R-2", 1, "PAID");
		sql("UPDATE cashier_bill SET adjusted_bill_id = 1 WHERE bill_id = 2");
		bill(3, "R-3", 1, "PAID");
		pay(1, CASH, "10.00", mary, "2026-12-30 08:00:00");
		pay(2, CASH, "20.00", mary, "2026-12-30 09:00:00");
		pay(3, CASH, "40.00", mary, "2026-12-30 10:00:00");
		signIn(mary);
		Map<String, Object> day = store.day(DAY, null);
		assertTotal(3, "70.00", day.get("total"));
		assertEquals(Arrays.asList(true, true, false), values(day, "payments", "billAdjusted"));
	}

	/** Mary's bill, and a payment that names provider 1; John recorded it, so it is John's, provider record or not. */
	@Test public void theCashierIsTheUserWhoRecordedThePayment() {
		bill(1, "R-1", 1, "PAID");
		sql("UPDATE cashier_bill SET creator = " + mary.getUserId() + " WHERE bill_id = 1");
		pay(1, CASH, "10.00", john, "2026-12-30 08:00:00");
		sql("UPDATE cashier_bill_payment SET provider_id = 1");
		assertTrue(Context.getProviderService().getProvidersByPerson(john.getPerson()).isEmpty());
		signIn(john);
		assertTotal(1, "10.00", store.day(DAY, null).get("total"));
		signIn(mary);
		assertTotal(0, "0.00", store.day(DAY, null).get("total"));
	}

	@Test public void aRetiredCashPointStillCounts() {
		bill(1, "R-1", 2, "PAID");
		pay(1, CASH, "10.00", mary, "2026-12-30 08:00:00");
		signIn(mary);
		assertEquals(Collections.singletonList("Old Cash Point"), values(store.day(DAY, null), "groups", "cashPoint"));
	}

	@Test public void aReferenceIsShownWhenThePaymentHoldsOne() {
		smallDay();
		sql("INSERT INTO cashier_payment_mode_attribute_type VALUES (1, 2, 0, 'Reference')");
		sql("INSERT INTO cashier_bill_payment_attribute VALUES (1, 2, 1, 'TEST-123')");
		signIn(mary);
		List<Object> references = values(store.day(DAY, null), "payments", "reference");
		assertNull(references.get(0));
		assertEquals("Reference: TEST-123", references.get(1));
	}

	@Test public void aDayWithoutPaymentsIsAnEmptyAnswerAndAFailureIsNot() {
		signIn(mary);
		Map<String, Object> day = store.day(DAY, null);
		assertTotal(0, "0.00", day.get("total"));
		assertEquals("the cashier is still named", 1, list(day, "cashiers").size());
		// A row that cannot be read. Changing a table instead would make H2 commit the users and roles of this test.
		bill(1, "R-1", 1, "PAID");
		pay(1, CASH, "NULL", mary, "2026-12-30 08:15:00");
		assertThrows(RuntimeException.class, () -> store.day(DAY, null));
	}

	@Test public void theFileHoldsTheSameRowsAndNoFormula() {
		smallDay();
		voidPayment(3, "2026-12-30 09:30:00");
		sql("INSERT INTO cashier_payment_mode_attribute_type VALUES (1, 2, 0, '=Reference')");
		sql("INSERT INTO cashier_bill_payment_attribute VALUES (1, 2, 1, '1+1')");
		signIn(mary);
		String[] lines = TakingsCsv.of(store.day(DAY, null)).split("\r\n");
		assertEquals(4, lines.length);
		assertTrue(lines[1], lines[1].contains(",payment,yes,2026-12-30 08:15,Test OPD Cash Point,Mary Cashier ("));
		assertTrue(lines[1], lines[1].contains(",Cash,R-1,100.00,LRD,"));
		assertTrue(lines[2], lines[2].contains("\"'=Reference: 1+1\""));
		assertTrue(lines[3], lines[3].contains(",voided,no,2026-12-30 09:00,"));
		assertTrue(lines[3], lines[3].contains(",50.00,LRD,,2026-12-30 09:30,"));
	}

	/** The menu entry is for those who take payments. */
	@Test public void theMenuEntryNamesTheSamePrivilege() throws Exception {
		Path routes = Paths.get("../../../packages/esm-liberia-reports-app/src/privileges.ts");
		if (!Files.exists(routes)) { routes = Paths.get("packages/esm-liberia-reports-app/src/privileges.ts"); }
		Assume.assumeTrue("the backend image builds this module alone", Files.exists(routes));
		String text = new String(Files.readAllBytes(routes), StandardCharsets.UTF_8);
		assertTrue(text.contains("'" + TakingsStore.OWN_PRIVILEGE + "', '" + TakingsStore.ALL_PRIVILEGE + "'"));
	}

	// --- helpers ----------------------------------------------------------------------------------

	private void bill(int id, String receipt, int cashPoint, String status) {
		sql("INSERT INTO cashier_bill (bill_id, receipt_number, provider_id, patient_id, cash_point_id, status, creator, date_created)"
		        + " VALUES (" + id + ", '" + receipt + "', 1, 2, " + cashPoint + ", '" + status + "', 1, '2026-12-30 08:00:00')");
	}

	/** The app sends the whole bill as amount, so it is made different here from what was tendered. */
	private void pay(int bill, int mode, String tendered, User cashier, String at) {
		sql("INSERT INTO cashier_bill_payment (bill_payment_id, bill_id, payment_mode_id, amount, amount_tendered, creator, date_created)"
		        + " VALUES (" + nextPayment++ + ", " + bill + ", " + mode + ", 999.00, " + tendered + ", " + cashier.getUserId() + ", '" + at + "')");
	}

	private int last() { return nextPayment - 1; }

	private void voidPayment(int id, String at) {
		sql("UPDATE cashier_bill_payment SET voided = TRUE, date_voided = '" + at + "' WHERE bill_payment_id = " + id);
	}

	private int nextRefund = 1;

	private void refund(int bill, String amount, String status, User completer, String at) {
		sql("INSERT INTO bill_refund (bill_refund_id, bill_id, refund_amount, refund_status, completer_id, date_completed, creator)"
		        + " VALUES (" + nextRefund++ + ", " + bill + ", " + amount + ", '" + status + "', "
		        + (completer == null ? "NULL, NULL" : completer.getUserId() + ", '" + at + "'") + ", 1)");
	}

	private void sql(String statement) {
		sessions.getCurrentSession().doWork(connection -> {
			try (Statement s = connection.createStatement()) { s.execute(statement); }
		});
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> list(Map<String, Object> day, String part) {
		return (List<Map<String, Object>>) day.get(part);
	}

	private static List<Object> values(Map<String, Object> day, String part, String key) {
		return list(day, part).stream().map(row -> row.get(key)).collect(Collectors.toCollection(ArrayList::new));
	}

	@SuppressWarnings("unchecked")
	private static void assertTotal(int count, String amount, Object total) {
		assertEquals(count, ((Map<String, Object>) total).get("count"));
		assertEquals(new BigDecimal(amount), ((Map<String, Object>) total).get("amount"));
	}

	private static void assertNothingOf(User other, Map<String, Object> day) {
		String everything = day.toString() + TakingsCsv.of(day);
		assertFalse(everything.contains(other.getUuid()));
		assertFalse(everything.contains(other.getUsername()));
		assertFalse(everything.contains("R-3"));
	}

	private static void signIn(User user) {
		Context.logout();
		Context.authenticate(user.getUsername(), PASSWORD);
	}

	/** A new user with this role's own privileges from roles-common.csv, and any extra ones. No provider record. */
	private User user(String givenName, String roleName, String... extra) throws Exception {
		Set<String> names = new HashSet<>(ModuleEntitlementsTest.grants(roleName, rows, new HashSet<String>()));
		names.addAll(Arrays.asList(extra));
		Role role = Context.getUserService().getRole(roleName);
		if (role == null) { role = new Role(roleName, roleName); }
		for (String name : names) { role.addPrivilege(privilege(name)); }
		Context.getUserService().saveRole(role);
		User user = new User(new Person());
		user.getPerson().addName(new PersonName(givenName, null, "Cashier"));
		user.getPerson().setGender("F");
		user.setUsername("takings-" + givenName.toLowerCase() + "-" + System.nanoTime());
		user.addRole(role);
		user = Context.getUserService().createUser(user, PASSWORD);
		Context.flushSession();
		return user;
	}

	private static Privilege privilege(String name) {
		Privilege privilege = Context.getUserService().getPrivilege(name);
		return privilege != null ? privilege : Context.getUserService().savePrivilege(new Privilege(name, name));
	}
}

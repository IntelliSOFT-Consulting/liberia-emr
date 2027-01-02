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

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.hibernate.FlushMode;
import org.hibernate.SessionFactory;
import org.openmrs.Allergy;
import org.openmrs.Condition;
import org.openmrs.Diagnosis;
import org.openmrs.DrugOrder;
import org.openmrs.Encounter;
import org.openmrs.MedicationDispense;
import org.openmrs.Obs;
import org.openmrs.Order;
import org.openmrs.TestOrder;
import org.openmrs.Visit;
import org.openmrs.api.DiagnosisService;
import org.openmrs.api.EncounterService;
import org.openmrs.api.MedicationDispenseService;
import org.openmrs.api.ObsService;
import org.openmrs.api.OrderService;
import org.openmrs.api.PatientService;
import org.openmrs.api.ProviderService;
import org.openmrs.api.UserService;
import org.openmrs.api.ValidationException;
import org.openmrs.api.VisitService;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccess.Access;
import org.openmrs.module.liberiaemr.reminders.ReminderAnswerMerge;
import org.openmrs.util.PrivilegeConstants;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.ContextAuthenticationException;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.support.StaticMethodMatcherPointcutAdvisor;

/** Attaches the module guard to encounter, observation, order, and diagnosis services, and to the FHIR DAOs that skip those services. */
public final class ModuleAccessInstaller {
	private static final Log log = LogFactory.getLog(ModuleAccessInstaller.class);
	static final Class<?>[] SERVICES = { EncounterService.class, ObsService.class, OrderService.class,
	        DiagnosisService.class };
	private static boolean installed;

	private ModuleAccessInstaller() { }

	/** OpenMRS will replace the advised proxies during the pending context refresh. */
	public static synchronized void resetForContextRefresh() {
		installed = false;
	}

	public static synchronized void install() {
		if (installed) { return; }
		ModuleAccessGuard guard = new ModuleAccessGuard();
		for (Class<?> service : SERVICES) { advise(service, guard); }
		adviseBillingVisits();
		adviseVisitSaves();
		adviseMerges();
		adviseVisitVoids();
		adviseBillingProviders();
		adviseOrderProviders();
		adviseCashPointReads();
		adviseBillSaves();
		adviseDispense();
		adviseDispenseService();
		adviseFhirWrites();
		advisePharmacyReads();
		adviseFhirSearches();
		adviseClientSearches();
		adviseVisitReads();
		adviseRecurringAppointmentWrites();
		advisePasswordChanges();
		PrintHistoryWrites.install();
		OwnAlerts.install();
		ReminderAnswerMerge.install();
		AllergyLists.install();
		DoseWrites.install();
		installed = true;
	}

	/** See {@link PasswordCharacters}, {@link PasswordAge} and {@link PasswordChange}. They run inside the transaction of the call, so they come last. */
	private static void advisePasswordChanges() {
		Object proxy = Context.getService(UserService.class);
		if (!(proxy instanceof Advised)) {
			log.error("A password change could not be followed");
			return;
		}
		((Advised) proxy).addAdvisor(new StaticMethodMatcherPointcutAdvisor(new PasswordCharacters.Checked()) {
			@Override
			public boolean matches(Method method, Class<?> targetClass) { return PasswordCharacters.SETTERS.contains(method.getName()); }
		});
		((Advised) proxy).addAdvisor(new StaticMethodMatcherPointcutAdvisor(new PasswordAge.Changed()) {
			@Override
			public boolean matches(Method method, Class<?> targetClass) { return PasswordAge.SETTERS.contains(method.getName()); }
		});
		((Advised) proxy).addAdvisor(new StaticMethodMatcherPointcutAdvisor(new PasswordChange.Changed()) {
			@Override
			public boolean matches(Method method, Class<?> targetClass) { return "changePassword".equals(method.getName()); }
		});
		((Advised) proxy).addAdvisor(new StaticMethodMatcherPointcutAdvisor(new PasswordChange.Saved()) {
			@Override
			public boolean matches(Method method, Class<?> targetClass) { return "saveUser".equals(method.getName()); }
		});
	}

	/**
	 * Appointments 2.1.0 authorizes single saves, status changes, and reschedules. Recurring saves
	 * go through a service with no {@code @Authorized} check, so a matrix role needs Appointments write.
	 */
	@SuppressWarnings({ "unchecked", "rawtypes" })
	private static void adviseRecurringAppointmentWrites() {
		try {
			Class type = Class.forName("org.openmrs.module.appointments.service.AppointmentRecurringPatternService");
			List<?> beans = Context.getRegisteredComponents(type);
			if (beans == null || beans.isEmpty()) {
				log.info("Recurring appointment writes stay on their own checks; the service is not installed");
				return;
			}
			RecurringAppointmentWrite advice = new RecurringAppointmentWrite();
			boolean advised = false;
			for (Object bean : beans) {
				if (!(bean instanceof Advised)) { continue; }
				((Advised) bean).addAdvisor(0, new StaticMethodMatcherPointcutAdvisor(advice) {
					@Override
					public boolean matches(Method method, Class<?> targetClass) {
						String name = method.getName();
						return "validateAndSave".equals(name) || "update".equals(name) || "changeStatus".equals(name);
					}
				});
				advised = true;
			}
			if (!advised) { log.warn("Module access could not advise recurring appointment writes"); }
		}
		catch (ClassNotFoundException e) {
			log.info("Recurring appointment writes stay on their own checks; appointments is not installed");
		}
		catch (RuntimeException e) {
			log.info("Recurring appointment writes stay on their own checks");
		}
	}

	/** Matrix roles need Appointments write. Everyone else keeps the appointments module's own check. */
	static void requireAppointmentWrite() {
		if (ModulePrivileges.matrixRole() && !ModuleAccess.APPOINTMENTS.allows(ModulePrivileges.current(), Access.WRITE)) {
			throw new ContextAuthenticationException("Module access denied");
		}
	}

	static final class RecurringAppointmentWrite implements MethodInterceptor {
		@Override
		public Object invoke(MethodInvocation invocation) throws Throwable {
			requireAppointmentWrite();
			return invocation.proceed();
		}
	}

	/**
	 * Only the three visit lookups a bill save performs. Listing methods are not advised, and the
	 * advice does nothing unless a bill POST opened {@link BillingVisitAccess}.
	 */
	private static void adviseBillingVisits() {
		Object proxy = Context.getService(VisitService.class);
		if (!(proxy instanceof Advised)) {
			log.warn("Module access could not advise visit lookups for billing");
			return;
		}
		((Advised) proxy).addAdvisor(0, new StaticMethodMatcherPointcutAdvisor(new BillingVisitAccess()) {
			@Override
			public boolean matches(Method method, Class<?> targetClass) {
				String name = method.getName();
				return "getVisit".equals(name) || "getVisitByUuid".equals(name) || "getActiveVisitsByPatient".equals(name);
			}
		});
	}

	/**
	 * {@code saveVisit} and {@code endVisit}, the two calls that run core's visit validator. While
	 * one runs for a matrix role that already holds the visit privilege it requires, the validator's
	 * encounter lookup may proceed so the visit date check still applies. No other visit method
	 * opens that scope.
	 */
	private static void adviseVisitSaves() {
		Object proxy = Context.getService(VisitService.class);
		if (!(proxy instanceof Advised)) {
			log.warn("Module access could not advise visit saves");
			return;
		}
		((Advised) proxy).addAdvisor(0, new StaticMethodMatcherPointcutAdvisor(new VisitSaveEncounterScope()) {
			@Override
			public boolean matches(Method method, Class<?> targetClass) {
				return "saveVisit".equals(method.getName()) || "endVisit".equals(method.getName());
			}
		});
	}

	/** See {@link PatientMergeEncounters}. It comes before the transaction, and core still checks the privileges of the merge. */
	private static void adviseMerges() {
		Object proxy = Context.getService(PatientService.class);
		if (!(proxy instanceof Advised)) {
			log.error("Merges could not be advised. Encounters that the user may not read would not be moved");
			return;
		}
		((Advised) proxy).addAdvisor(0, new StaticMethodMatcherPointcutAdvisor(new PatientMergeEncounters()) {
			@Override
			public boolean matches(Method method, Class<?> targetClass) { return "mergePatients".equals(method.getName()); }
		});
		// Inside the transaction, and before ReminderAnswerMerge, which reads.
		((Advised) proxy).addAdvisor(new StaticMethodMatcherPointcutAdvisor(new PatientMergeEncounters.Lock()) {
			@Override
			public boolean matches(Method method, Class<?> targetClass) { return "mergePatients".equals(method.getName()); }
		});
	}

	/** See {@link VisitVoids}. Before core's own handler, which voids the encounters first. FHIR voids a visit in its DAO. */
	private static void adviseVisitVoids() {
		List<Object> proxies = new ArrayList<>();
		proxies.add(Context.getService(VisitService.class));
		proxies.add(Context.getService(PatientService.class));
		try { proxies.addAll(Context.getRegisteredComponents(Class.forName("org.openmrs.module.fhir2.api.dao.FhirVisitDao"))); }
		catch (ClassNotFoundException e) { log.info("FHIR visit deletes are not advised; FHIR is not installed"); }
		for (Object proxy : proxies) {
			if (!(proxy instanceof Advised)) {
				log.error("Deleting a visit or a client could not be advised");
				continue;
			}
			String voids = proxy instanceof VisitService ? "voidVisit" : proxy instanceof PatientService ? "voidPatient" : "delete";
			boolean fhir = "delete".equals(voids);
			MethodInterceptor rule = new VisitVoids();
			((Advised) proxy).addAdvisor(0, new StaticMethodMatcherPointcutAdvisor(fhir ? new FhirAnswer(rule) : rule) {
				@Override
				public boolean matches(Method method, Class<?> targetClass) { return voids.equals(method.getName()); }
			});
		}
	}

	/** Answers a refusal over FHIR with 422 and its reason. */
	static final class FhirAnswer implements MethodInterceptor {
		private final MethodInterceptor rule;

		FhirAnswer(MethodInterceptor rule) { this.rule = rule; }

		@Override
		public Object invoke(MethodInvocation invocation) throws Throwable {
			try { return rule.invoke(invocation); }
			catch (ValidationException e) { throw DispenseAdvice.unprocessable(e); }
		}
	}

	/**
	 * Bill save resolves the cashier with {@code getProvidersByPerson}. A supplied cashier is
	 * resolved by uuid while the body is bound, which is the same POST. Provider search stays denied.
	 */
	private static void adviseBillingProviders() {
		Object proxy = Context.getService(ProviderService.class);
		if (!(proxy instanceof Advised)) {
			log.warn("Module access could not advise provider lookups for billing");
			return;
		}
		((Advised) proxy).addAdvisor(0, new StaticMethodMatcherPointcutAdvisor(new BillingProviderAccess()) {
			@Override
			public boolean matches(Method method, Class<?> targetClass) {
				String name = method.getName();
				return "getProvider".equals(name) || "getProviderByUuid".equals(name) || "getProvidersByPerson".equals(name);
			}
		});
	}

	/** Orderer binding. Provider search is not advised. */
	private static void adviseOrderProviders() {
		Object proxy = Context.getService(ProviderService.class);
		if (!(proxy instanceof Advised)) {
			log.warn("Module access could not advise provider lookups for orders");
			return;
		}
		((Advised) proxy).addAdvisor(0, new StaticMethodMatcherPointcutAdvisor(new OrderProviderAccess()) {
			@Override
			public boolean matches(Method method, Class<?> targetClass) {
				String name = method.getName();
				return "getProvider".equals(name) || "getProviderByUuid".equals(name);
			}
		});
	}

	/**
	 * Cashier 2.3.0 authorizes cash-point reads with Manage Cashier Metadata. The approved billing
	 * bundle grants View Cashier Metadata. Only get methods are proxied, and only for that view.
	 */
	@SuppressWarnings({ "unchecked", "rawtypes" })
	private static void adviseCashPointReads() {
		try {
			Class type = Class.forName("org.openmrs.module.billing.api.CashPointService");
			Object proxy = Context.getService(type);
			if (!(proxy instanceof Advised)) {
				log.warn("Module access could not advise cash-point reads for billing");
				return;
			}
			((Advised) proxy).addAdvisor(0, new StaticMethodMatcherPointcutAdvisor(new BillingMetadataAccess()) {
				@Override
				public boolean matches(Method method, Class<?> targetClass) {
					String name = method.getName();
					return name.startsWith("get");
				}
			});
		}
		catch (ClassNotFoundException e) {
			log.info("Cash-point reads stay on their own privilege checks; billing is not installed");
		}
		catch (RuntimeException e) {
			log.info("Cash-point reads stay on their own privilege checks");
		}
	}

	/** A paid bill whose payment was cancelled waits for payment again. See {@link BillPaymentStatus}. */
	@SuppressWarnings({ "unchecked", "rawtypes" })
	private static void adviseBillSaves() {
		try {
			Class type = Class.forName("org.openmrs.module.billing.api.BillService");
			Object proxy = Context.getService(type);
			if (!(proxy instanceof Advised)) {
				log.warn("Module access could not advise bill saves");
				return;
			}
			((Advised) proxy).addAdvisor(0, new StaticMethodMatcherPointcutAdvisor(new BillPaymentStatus()) {
				@Override
				public boolean matches(Method method, Class<?> targetClass) { return "saveBill".equals(method.getName()); }
			});
		}
		catch (ClassNotFoundException e) {
			log.info("Bill saves are not advised; billing is not installed");
		}
		catch (RuntimeException e) {
			log.warn("Module access could not advise bill saves", e);
		}
	}

	/**
	 * MedicationRequest and MedicationDispense reads skip OrderService, so a pharmacy writer who was
	 * not given Get Orders or Get Medication Dispense cannot load the worklist. The privilege lasts
	 * for the read call only, and only after pharmacy read is already allowed. It is not Get Encounters.
	 */
	private static void advisePharmacyReads() {
		try {
			adviseFhirRead("org.openmrs.module.fhir2.api.dao.FhirMedicationRequestDao", PrivilegeConstants.GET_ORDERS);
			adviseFhirRead("org.openmrs.module.fhir2.api.dao.FhirMedicationDispenseDao",
			    PrivilegeConstants.GET_MEDICATION_DISPENSE);
		}
		catch (ClassNotFoundException e) {
			log.info("Pharmacy reads stay on their own privilege checks; FHIR is not installed");
		}
		catch (RuntimeException e) {
			log.info("Pharmacy reads stay on their own privilege checks");
		}
	}

	/**
	 * The FHIR resources that belong to an encounter or to a module. FHIR reads a visit as an Encounter, a diagnosis
	 * as a Condition, and an immunization from its observations. See {@link FhirReadableRecords}.
	 */
	private static void adviseFhirSearches() {
		for (String resource : new String[] { "Encounter", "Visit", "Observation", "DiagnosticReport", "Diagnosis",
		        "MedicationRequest", "ServiceRequest", "MedicationDispense" }) {
			adviseFhirRecords(resource);
		}
	}

	/** See {@link ClientSearches}. After the others, so that it comes before them. */
	private static void adviseClientSearches() {
		List<String> resources = new ArrayList<>(ClientSearches.RECORDS);
		resources.add(ClientSearches.PATIENT);
		for (String resource : resources) {
			boolean advised = false;
			try {
				advised = ClientSearches.advise(Context.getRegisteredComponents(
				    Class.forName("org.openmrs.module.fhir2.api.dao.Fhir" + resource + "Dao")), resource);
				if (!advised) { log.error("FHIR " + resource + " searches are refused, because their DAO could not be advised"); }
			}
			catch (ClassNotFoundException e) {
				log.info("FHIR " + resource + " searches are not advised; FHIR is not installed");
				advised = true;
			}
			catch (RuntimeException | LinkageError e) {
				log.error("FHIR " + resource + " searches are refused, because their DAO could not be advised", e);
			}
			ClientSearches.decided(resource, advised);
		}
	}

	/** Each on its own. One that cannot be advised is remembered, and the response filter then leaves out its records. */
	private static void adviseFhirRecords(String resource) {
		boolean advised = false;
		try {
			advised = FhirReadableRecords.advise(Context.getRegisteredComponents(
			    Class.forName("org.openmrs.module.fhir2.api.dao.Fhir" + resource + "Dao")), resource);
			if (!advised) { log.error("Module access could not advise FHIR " + resource + " reads"); }
		}
		catch (ClassNotFoundException e) {
			log.info("FHIR " + resource + " reads are not advised; FHIR is not installed");
			advised = true;
		}
		catch (RuntimeException e) {
			log.error("Module access could not advise FHIR " + resource + " reads", e);
		}
		FhirReadableRecords.decided(resource, advised);
	}

	/**
	 * Whether this FHIR resource is served without being decided before it is counted. A role without Get Encounters
	 * is then given none of it.
	 */
	public static boolean undecided(String resource) { return FhirReadableRecords.undecided(resource); }

	/** Whether the total of some FHIR search can count more than the caller may read. */
	public static boolean anyUndecided() { return FhirReadableRecords.anyUndecided(); }

	/** A visit is rendered with its encounters, which no guarded service returns. */
	private static void adviseVisitReads() {
		Object proxy = Context.getService(VisitService.class);
		if (!(proxy instanceof Advised)) {
			log.warn("Module access could not advise visit reads");
			return;
		}
		((Advised) proxy).addAdvisor(0, new StaticMethodMatcherPointcutAdvisor(new VisitRead()) {
			@Override
			public boolean matches(Method method, Class<?> targetClass) {
				String name = method.getName();
				return "getVisit".equals(name) || "getVisitByUuid".equals(name) || name.startsWith("getVisits")
				        || "getAllVisits".equals(name) || name.startsWith("getActiveVisits");
			}
		});
	}

	static final class VisitRead implements MethodInterceptor {
		@Override
		public Object invoke(MethodInvocation invocation) throws Throwable {
			Object result = invocation.proceed();
			ModuleAccessGuard.holdAnswers();
			return result;
		}
	}

	private static void adviseFhirRead(String daoName, String privilege) throws ClassNotFoundException {
		Class<?> daoType = Class.forName(daoName);
		List<?> beans = Context.getRegisteredComponents(daoType);
		if (beans == null || beans.isEmpty()) { return; }
		PharmacyFhirRead advice = new PharmacyFhirRead(privilege);
		for (Object bean : beans) {
			if (!(bean instanceof Advised)) { continue; }
			((Advised) bean).addAdvisor(0, new StaticMethodMatcherPointcutAdvisor(advice) {
				@Override
				public boolean matches(Method method, Class<?> targetClass) {
					String name = method.getName();
					return "get".equals(name) || "getSearchResults".equals(name) || "getSearchResultsCount".equals(name);
				}
			});
		}
	}

	@SuppressWarnings({ "unchecked", "rawtypes" })
	private static void advise(Class service, ModuleAccessGuard guard) {
		Object proxy = Context.getService(service);
		if (!(proxy instanceof Advised)) {
			log.warn("Module access could not advise " + service.getName());
			return;
		}
		((Advised) proxy).addAdvisor(0, new StaticMethodMatcherPointcutAdvisor(guard) {
			@Override
			public boolean matches(Method method, Class<?> targetClass) { return true; }
		});
	}

	/** FHIR MedicationDispense is saved by its DAO, after the translator has set the drug order. */
	private static void adviseDispense() {
		try {
			Class<?> daoType = Class.forName("org.openmrs.module.fhir2.api.dao.FhirMedicationDispenseDao");
			List<?> beans = Context.getRegisteredComponents(daoType);
			if (beans == null || beans.isEmpty() || !(beans.get(0) instanceof Advised)) {
				log.info("Medication dispense stays on its own privilege checks; the FHIR DAO is not installed");
				return;
			}
			((Advised) beans.get(0)).addAdvisor(0, new StaticMethodMatcherPointcutAdvisor(new DispenseAdvice()) {
				@Override
				public boolean matches(Method method, Class<?> targetClass) {
					return "createOrUpdate".equals(method.getName()) || "delete".equals(method.getName());
				}
			});
		}
		catch (ClassNotFoundException e) {
			log.info("Medication dispense stays on its own privilege checks; FHIR is not installed");
		}
		catch (RuntimeException e) {
			log.info("Medication dispense stays on its own privilege checks");
		}
	}

	/**
	 * REST {@code medicationdispense} saves here. Added last, so OpenMRS has already checked the privilege. Voiding does
	 * not pass through this call.
	 */
	private static void adviseDispenseService() {
		Object proxy = Context.getService(MedicationDispenseService.class);
		if (!(proxy instanceof Advised)) {
			log.warn("Module access could not advise medication dispense saves");
			return;
		}
		((Advised) proxy).addAdvisor(new StaticMethodMatcherPointcutAdvisor(new DispenseSave()) {
			@Override
			public boolean matches(Method method, Class<?> targetClass) {
				return "saveMedicationDispense".equals(method.getName());
			}
		});
	}

	static final class DispenseSave implements MethodInterceptor {
		@Override
		public Object invoke(MethodInvocation invocation) throws Throwable {
			// A merge moves a dispense as it is.
			if (ModulePrivileges.matrixRole() && !PatientMergeEncounters.running()) { DispenseRule.require((MedicationDispense) invocation.getArguments()[0]); }
			return invocation.proceed();
		}
	}

	/**
	 * FHIR2 4.2.0 saves these four resources with {@code Session.saveOrUpdate}. Observation update
	 * is not among them: {@code FhirObservationServiceImpl.applyUpdate} calls {@code ObsService.saveObs}.
	 * A FHIR encounter that represents a visit is saved by FhirVisitService and is not a module record.
	 */
	private static void adviseFhirWrites() {
		try {
			adviseFhir("org.openmrs.module.fhir2.api.dao.FhirEncounterDao", Encounter.class);
			adviseFhir("org.openmrs.module.fhir2.api.dao.FhirObservationDao", Obs.class);
			adviseFhir("org.openmrs.module.fhir2.api.dao.FhirMedicationRequestDao", DrugOrder.class);
			adviseFhir("org.openmrs.module.fhir2.api.dao.FhirServiceRequestDao", TestOrder.class);
			// These keep their client. OpenMRS checks the privileges.
			adviseFhir("org.openmrs.module.fhir2.api.dao.FhirConditionDao", Condition.class);
			adviseFhir("org.openmrs.module.fhir2.api.dao.FhirAllergyIntoleranceDao", Allergy.class);
			adviseFhir("org.openmrs.module.fhir2.api.dao.FhirDiagnosisDao", Diagnosis.class);
			adviseFhir("org.openmrs.module.fhir2.api.dao.FhirVisitDao", Visit.class);
		}
		catch (ClassNotFoundException e) {
			log.info("FHIR clinical writes stay on their service checks; FHIR is not installed");
		}
		catch (RuntimeException e) {
			log.info("FHIR clinical writes stay on their service checks");
		}
	}

	private static void adviseFhir(String daoName, Class<?> recordType) throws ClassNotFoundException {
		Class<?> daoType = Class.forName(daoName);
		List<?> beans = Context.getRegisteredComponents(daoType);
		if (beans == null || beans.isEmpty()) { return; }
		FhirWriteAdvice advice = new FhirWriteAdvice(recordType);
		for (Object bean : beans) {
			if (!(bean instanceof Advised)) { continue; }
			((Advised) bean).addAdvisor(0, new StaticMethodMatcherPointcutAdvisor(advice) {
				@Override
				public boolean matches(Method method, Class<?> targetClass) {
					return "createOrUpdate".equals(method.getName()) || "delete".equals(method.getName());
				}
			});
		}
	}

	static final class FhirWriteAdvice implements MethodInterceptor {
		private final Class<?> recordType;
		private final ModuleAccessGuard guard = new ModuleAccessGuard();

		FhirWriteAdvice(Class<?> recordType) { this.recordType = recordType; }

		@Override
		public Object invoke(MethodInvocation invocation) throws Throwable {
			Object[] arguments = invocation.getArguments() == null ? new Object[0] : invocation.getArguments();
			for (Object argument : arguments) {
				if (argument instanceof String) {
					PrintHistoryWrites.requireDelete(recordType, (String) argument);
					DoseWrites.requireDelete(recordType, (String) argument);
				}
				else {
					PrintHistoryWrites.require(argument);
					DoseWrites.require(argument);
					EncounterContents.require(argument);
				}
			}
			if (!ofAModule() || !ModulePrivileges.matrixRole()) { return invocation.proceed(); }
			boolean delete = "delete".equals(invocation.getMethod().getName());
			List<String> proxied = new ArrayList<>();
			try {
				if (delete) {
					Object id = invocation.getArguments() == null || invocation.getArguments().length == 0 ? null
					        : invocation.getArguments()[0];
					if (!(id instanceof String)) { throw new ContextAuthenticationException("Module access denied"); }
					guard.authorizeFhirDelete(recordType, (String) id, proxied);
				}
				else {
					Object record = argument(invocation.getArguments());
					if (record == null) { throw new ContextAuthenticationException("Module access denied"); }
					guard.authorizeFhir(record, proxied);
				}
				return invocation.proceed();
			}
			finally {
				for (int i = proxied.size() - 1; i >= 0; i--) { Context.removeProxyPrivilege(proxied.get(i)); }
			}
		}

		private boolean ofAModule() {
			return Encounter.class.equals(recordType) || Obs.class.equals(recordType) || Order.class.isAssignableFrom(recordType);
		}

		private static Object argument(Object[] args) {
			if (args == null) { return null; }
			for (Object arg : args) {
				if (arg instanceof Encounter || arg instanceof Obs || arg instanceof Order) { return arg; }
			}
			return null;
		}
	}

	static final class PharmacyFhirRead implements MethodInterceptor {
		private final String privilege;

		PharmacyFhirRead(String privilege) { this.privilege = privilege; }

		@Override
		public Object invoke(MethodInvocation invocation) throws Throwable {
			if (!ModulePrivileges.matrixRole()
			        || !ModuleAccess.PHARMACY.allows(ModulePrivileges.current(), Access.READ)) {
				return invocation.proceed();
			}
			boolean added = false;
			if (!ModulePrivileges.own(privilege)) {
				Context.addProxyPrivilege(privilege);
				added = true;
			}
			try {
				return invocation.proceed();
			}
			finally {
				if (added) { Context.removeProxyPrivilege(privilege); }
			}
		}
	}

	static final class DispenseAdvice implements MethodInterceptor {
		@Override
		public Object invoke(MethodInvocation invocation) throws Throwable {
			if (!ModulePrivileges.matrixRole()) { return invocation.proceed(); }
			boolean delete = "delete".equals(invocation.getMethod().getName());
			List<String> proxied = new ArrayList<>();
			try {
				MedicationDispense dispense = delete ? load(invocation.getArguments()) : argument(invocation.getArguments());
				ModuleAccessGuard.authorizeDispense(dispense, delete, proxied);
				return invocation.proceed();
			}
			catch (ValidationException e) {
				throw unprocessable(e);
			}
			finally {
				for (int i = proxied.size() - 1; i >= 0; i--) { Context.removeProxyPrivilege(proxied.get(i)); }
			}
		}

		/** FHIR answers this with 422 and the reason, and any other exception with 500. Its library is only there with fhir2. */
		private static RuntimeException unprocessable(ValidationException e) {
			try {
				return (RuntimeException) Class.forName("ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException")
				        .getConstructor(String.class).newInstance(e.getMessage());
			}
			catch (ReflectiveOperationException | LinkageError unavailable) {
				return e;
			}
		}

		private static MedicationDispense argument(Object[] args) {
			if (args == null) { return null; }
			for (Object arg : args) {
				if (arg instanceof MedicationDispense) { return (MedicationDispense) arg; }
			}
			return null;
		}

		@SuppressWarnings("unchecked")
		private static MedicationDispense load(Object[] args) {
			if (args == null || args.length == 0 || !(args[0] instanceof String)) { return null; }
			SessionFactory factory = Context.getRegisteredComponents(SessionFactory.class).get(0);
			List<MedicationDispense> rows = factory.getCurrentSession()
			        .createQuery("from MedicationDispense where uuid = :uuid")
			        .setParameter("uuid", args[0])
			        .setFlushMode(FlushMode.MANUAL)
			        .list();
			return rows == null || rows.isEmpty() ? null : rows.get(0);
		}
	}
}

/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.web.moduleaccess;

import java.io.IOException;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.servlet.http.HttpServletRequest;
import org.hibernate.FlushMode;
import org.hibernate.SessionFactory;
import org.hibernate.query.Query;
import org.openmrs.api.context.Context;
import org.openmrs.module.webservices.rest.SimpleObject;
import org.openmrs.module.webservices.rest.web.response.ConversionException;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

/**
 * Reads references in a request body as uuids (LE-719). An object inside the body that has a uuid reaches the resource as
 * that uuid. So a page can send back an object as it read it.
 *
 * <p>The {@link #PARTS} of a record are written together with it, such as the observations of an encounter and the names of a
 * person. They keep their values, and references inside them are treated in the same way. A part that is stored already
 * belongs to the record that is written. Whatever is not listed there is a reference.
 *
 * <p>Spring calls this with the body that it has read for the controller, in every format. The rule is the same for every user.
 */
@ControllerAdvice
public class RestReferences extends RequestBodyAdviceAdapter {
	private static final String UUID = "uuid";
	/** Settings by name. Their names are not properties of a record. */
	private static final Set<String> NAMED_VALUES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList("userProperties",
	    "properties", "parameters", "parameterMappings", "parameterValues")));
	/** An order template is stored as the text that was sent. */
	private static final String TEMPLATE = "template";
	private static final String PERSON = "org.openmrs.Person";
	private static final String ORDER = "org.openmrs.Order";
	/** What a page may send with the uuid of a stored person: how it shows the person. */
	private static final Set<String> SHOWN = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(UUID, "display", "links")));
	private static final Set<String> ACCOUNTS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList("user", "provider")));
	/** What belongs to a person, and is saved at the person's own address. */
	private static final Set<String> OF_A_PERSON = Collections.unmodifiableSet(new HashSet<>(Arrays.asList("names", "preferredName", "gender",
	    "age", "birthdate", "birthdateEstimated", "birthtime", "dead", "deathDate", "causeOfDeath", "causeOfDeathNonCoded", "addresses",
	    "preferredAddress", "attributes")));
	/** By the resource, and then by the property. */
	private static final Map<String, Map<String, Part>> PARTS = new HashMap<>();

	/** What is written together with its record. */
	static final class Part {
		/** Null when it is not a stored record but a description of one, which its module reads itself. */
		final String entity;
		/** Which stored ones ({@code x}) belong to the record with the uuid {@code :owner}. */
		final String belongs;
		/** Under which name its own parts are listed. */
		final String kind;

		Part(String entity, String belongs, String kind) {
			this.entity = entity;
			this.belongs = belongs;
			this.kind = kind;
		}
	}

	private static void part(String resource, String property, String entity, String belongs, String kind) {
		PARTS.computeIfAbsent(resource, none -> new HashMap<>()).put(property, new Part(entity, belongs, kind));
	}

	private static void owned(String resource, String property, String entity, String owner) {
		part(resource, property, entity, "x." + owner + ".uuid = :owner", "");
	}

	static {
		part("encounter", "obs", "org.openmrs.Obs", "x.encounter.uuid = :owner", "answer");
		part("answer", "groupMembers", "org.openmrs.Obs", "x.encounter.uuid = :owner", "answer");
		owned("encounter", "orders", ORDER, "encounter");
		owned("encounter", "encounterProviders", "org.openmrs.EncounterProvider", "encounter");
		owned("encounter", "diagnoses", "org.openmrs.Diagnosis", "encounter");
		part("obs", "groupMembers", "org.openmrs.Obs", "(x.obsGroup.uuid = :owner or x.encounter.id in "
		        + "(select g.encounter.id from org.openmrs.Obs g where g.uuid = :owner))", "obs");
		owned("ordergroup", "orders", ORDER, "orderGroup");
		owned("allergy", "reactions", "org.openmrs.AllergyReaction", "allergy");

		owned("patient", "identifiers", "org.openmrs.PatientIdentifier", "patient");
		for (String name : new String[] { "names", "preferredName" }) { owned("person", name, "org.openmrs.PersonName", "person"); }
		for (String address : new String[] { "addresses", "preferredAddress" }) { owned("person", address, "org.openmrs.PersonAddress", "person"); }
		owned("person", "attributes", "org.openmrs.PersonAttribute", "person");
		part("patientprofile", "relationships", "org.openmrs.Relationship", "(x.personA.uuid = :owner or x.personB.uuid = :owner)", "");
		owned("visit", "attributes", "org.openmrs.VisitAttribute", "visit");
		owned("provider", "attributes", "org.openmrs.ProviderAttribute", "provider");
		owned("location", "attributes", "org.openmrs.LocationAttribute", "location");
		owned("programenrollment", "states", "org.openmrs.PatientState", "patientProgram");
		owned("programenrollment", "attributes", "org.openmrs.PatientProgramAttribute", "patientProgram");

		owned("concept", "names", "org.openmrs.ConceptName", "concept");
		owned("concept", "descriptions", "org.openmrs.ConceptDescription", "concept");
		owned("concept", "mappings", "org.openmrs.ConceptMap", "concept");
		owned("concept", "attributes", "org.openmrs.ConceptAttribute", "concept");
		owned("drug", "drugReferenceMaps", "org.openmrs.DrugReferenceMap", "drug");
		owned("drug", "ingredients", "org.openmrs.DrugIngredient", "drug");
		owned("orderset", "orderSetMembers", "org.openmrs.OrderSetMember", "orderSet");
		owned("form", "resources", "org.openmrs.FormResource", "form");
		owned("alert", "recipients", "org.openmrs.notification.AlertRecipient", "alert");

		owned("cohort", "attributes", "org.openmrs.module.cohort.CohortAttribute", "cohort");
		part("cohort", "cohortMembers", "org.openmrs.module.cohort.CohortMember", "x.cohort.uuid = :owner", "member");
		part("member", "attributes", "org.openmrs.module.cohort.CohortMemberAttribute", "x.cohortMember.cohort.uuid = :owner", "");
		owned("cohortmember", "attributes", "org.openmrs.module.cohort.CohortMemberAttribute", "cohortMember");
		String billing = "org.openmrs.module.billing.api.model.";
		owned("bill", "lineItems", billing + "BillLineItem", "bill");
		part("bill", "payments", billing + "Payment", "x.bill.uuid = :owner", "billpayment");
		owned("payment", "attributes", billing + "PaymentAttribute", "owner");
		part("billpayment", "attributes", billing + "PaymentAttribute", "x.owner.bill.uuid = :owner", "");
		owned("paymentMode", "attributeTypes", billing + "PaymentModeAttributeType", "owner");
		owned("billExemption", "rules", billing + "BillExemptionRule", "billExemption");
		owned("billableService", "servicePrices", billing + "CashierItemPrice", "billableService");
		part("stockoperation", "stockOperationItems", null, null, "");
		part("stockoperationaction", "lineItems", null, null, "");
		part("stockoperationbatchnumbers", "batchNumbers", null, null, "");
		part("dispenserequest", "dispenseItems", null, null, "");
		part("userrolescope", "locations", null, null, "");
		part("userrolescope", "operationTypes", null, null, "");
	}

	/** Every part that is a stored record, for a test that reads them all. */
	static Collection<Part> stored() {
		List<Part> all = new ArrayList<>();
		PARTS.values().forEach(parts -> parts.values().stream().filter(part -> part.entity != null).forEach(all::add));
		return all;
	}

	/**
	 * A uuid in place of the object that was sent. REST asks it for the uuid and finds the record by it. As a map, and not as
	 * text, it is taken wherever the object was.
	 */
	static final class Reference extends LinkedHashMap<String, Object> {
		private static final long serialVersionUID = 1L;
		private final String uuid;

		Reference(String uuid) { this.uuid = uuid; }

		@Override
		public Object get(Object key) { return UUID.equals(key) ? uuid : null; }

		@Override
		public boolean equals(Object other) { return other instanceof Reference && uuid.equals(((Reference) other).uuid); }

		@Override
		public int hashCode() { return uuid.hashCode(); }

		@Override
		public String toString() { return uuid; }
	}

	// --- where it is called ------------------------------------------------------------------------------------

	/** Controllers that read the body into classes of their own take uuids from it. */
	@Override
	public boolean supports(MethodParameter parameter, Type type, Class<? extends HttpMessageConverter<?>> converter) {
		return (Map.class.isAssignableFrom(parameter.getParameterType()) || Collection.class.isAssignableFrom(parameter.getParameterType())
		        || parameter.getParameterType() == Object.class)
		        // Our own read what they need from the body, and have no resources.
		        && !parameter.getContainingClass().getName().startsWith("org.openmrs.module.liberiaemr.");
	}

	@Override
	public Object afterBodyRead(Object body, HttpInputMessage message, MethodParameter parameter, Type type,
	        Class<? extends HttpMessageConverter<?>> converter) {
		RequestAttributes request = RequestContextHolder.getRequestAttributes();
		Object values = request == null ? null
		        : request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
		Map<?, ?> path = values instanceof Map ? (Map<?, ?>) values : Collections.emptyMap();
		Object resource = path.containsKey("subResource") ? path.get("subResource") : path.get("resource");
		new RestReferences.Body((String) path.get(UUID)).record(body, resource == null ? "" : resource.toString());
		return body;
	}

	/**
	 * A new observation can be sent as a parameter next to its file. The parameter cannot be replaced, so it has to be
	 * written as it would be read: with uuids alone.
	 */
	static boolean plainParameter(HttpServletRequest request, String resource) {
		String json = request.getParameter("json");
		if (json == null) { return true; }
		try {
			Body body = new Body(null);
			body.record(SimpleObject.parseJson(json), resource);
			return !body.changed;
		}
		catch (IOException | ConversionException e) { return false; }
	}

	// --- one body ------------------------------------------------------------------------------------------------

	private static final class Body {
		/** The record of the address. Null when it is a new one. */
		private String owner;
		private final boolean isNew;
		private boolean changed;

		Body(String owner) {
			this.owner = owner;
			isNew = owner == null;
		}

		@SuppressWarnings("unchecked")
		void record(Object body, String resource) {
			if (body instanceof Collection) {
				for (Object each : (Collection<?>) body) { record(each, resource); }
			}
			if (!(body instanceof Map)) { return; }
			Map<String, Object> record = (Map<String, Object>) body;
			if ("patientprofile".equals(resource) && record.get("patient") instanceof Map) { client((Map<String, Object>) record.get("patient")); }
			if ("patient".equals(resource)) { client(record); }
			if (ACCOUNTS.contains(resource) && record.get("person") instanceof Map) { ofAnAccount((Map<String, Object>) record.get("person")); }
			values(record, resource);
		}

		/**
		 * The person of a patient is the patient. A page that got no answer sends a new client again, with the same uuid. A new
		 * client can also be a person who is stored already, such as a member of the staff, who is then sent by uuid.
		 */
		@SuppressWarnings("unchecked")
		private void client(Map<String, Object> patient) {
			if (!isNew) { return; }
			Object sent = patient.get("person");
			Map<String, Object> person = sent instanceof Map ? (Map<String, Object>) sent : null;
			Object uuid = person == null ? sent : person.get(UUID);
			for (Object each : new Object[] { uuid, patient.get(UUID) }) {
				if (each instanceof String && stored("org.openmrs.Patient", (String) each)) { throw new ConversionException("This client is stored already"); }
			}
			if (person == null || !(uuid instanceof String)) { return; }
			if (!stored(PERSON, (String) uuid)) {
				owner = (String) uuid;
				return;
			}
			if (!SHOWN.containsAll(person.keySet())) { throw new ConversionException("This person is stored already"); }
			patient.put("person", uuid);
			changed = true;
		}

		/** An account names its person. Details of a stored person would be lost here, so the page is told. */
		private void ofAnAccount(Map<String, Object> person) {
			Object uuid = person.get(UUID);
			if (uuid instanceof String && person.keySet().stream().anyMatch(OF_A_PERSON::contains) && stored(PERSON, (String) uuid)) {
				throw new ConversionException("Save the details of a person at the address of the person");
			}
		}

		private void values(Map<String, Object> record, String kind) {
			for (Map.Entry<String, Object> property : record.entrySet()) { property.setValue(value(property.getKey(), property.getValue(), kind)); }
		}

		@SuppressWarnings("unchecked")
		private Object value(String property, Object value, String kind) {
			Part part = PARTS.getOrDefault(kind, Collections.emptyMap()).get(property);
			if (part != null) {
				parts(property, value instanceof Collection ? (Collection<Object>) value : Collections.singleton(value), part);
				return value;
			}
			if (value instanceof Collection) {
				List<Object> each = new ArrayList<>();
				for (Object element : (Collection<?>) value) { each.add(value(property, element, kind)); }
				return each;
			}
			if (!(value instanceof Map) || "orderTemplate".equals(kind) && TEMPLATE.equals(property)) { return value; }
			Map<String, Object> object = (Map<String, Object>) value;
			Object uuid = object.get(UUID);
			if ("person".equals(property) && ("patient".equals(kind) || ACCOUNTS.contains(kind) && uuid instanceof String && !stored(PERSON, (String) uuid))) {
				component(object, "person", false);
				return object;
			}
			if ("patient".equals(property) && "patientprofile".equals(kind)) {
				component(object, "patient", false);
				return object;
			}
			if (uuid instanceof String) {
				changed |= object.size() > 1;
				return new Reference((String) uuid);
			}
			component(object, "", NAMED_VALUES.contains(property));
			return object;
		}

		/** An object that is no stored record. It can name one only by a uuid, and has properties of its own only. */
		private void component(Map<String, Object> object, String kind, boolean named) {
			if (!(object.get(UUID) instanceof String)) { changed |= object.containsKey(UUID) && object.remove(UUID) != null; }
			if (!named) { changed |= object.entrySet().removeIf(RestReferences::notItsOwn); }
			values(object, kind);
		}

		@SuppressWarnings("unchecked")
		private void parts(String property, Collection<Object> sent, Part part) {
			Set<String> uuids = new HashSet<>();
			for (Object each : sent) {
				Object uuid = each instanceof Map ? ((Map<?, ?>) each).get(UUID) : each;
				if (uuid instanceof String) { uuids.add((String) uuid); }
			}
			if (part.entity != null && !uuids.isEmpty()) { belong(property, uuids, part); }
			for (Object each : sent) {
				if (each instanceof Map) { component((Map<String, Object>) each, part.kind, part.entity == null); }
			}
		}

		/** One question for all. Those that are not found by their exact uuid are asked for one by one, as REST will do it. */
		private void belong(String property, Set<String> uuids, Part part) {
			Set<String> open = new HashSet<>(uuids);
			if (owner != null) {
				open.removeAll(query("select x.uuid from " + part.entity + " x where x.uuid in (:uuids) and " + part.belongs, String.class)
				        .setParameterList("uuids", uuids).setParameter("owner", owner).list());
			}
			for (String uuid : uuids) {
				// Orders are named by uuid here.
				if (ORDER.equals(part.entity) && found("orderNumber", ORDER, uuid)) {
					throw new ConversionException("An order is named by its uuid, and not by its number " + uuid);
				}
			}
			for (String uuid : open) {
				if (stored(part.entity, uuid)) {
					throw new ConversionException("The " + property + " " + uuid + " belongs to another record");
				}
			}
		}
	}

	/** A name such as {@code visit.location.name}, and a number of the database. Neither is a value that a page reads or sends. */
	private static boolean notItsOwn(Map.Entry<String, Object> property) {
		String name = property.getKey();
		return name.matches(".*[.\\[\\]()].*") || name.matches("(?i)id|.*id") && !name.matches("(?i)uuid|.*uuid") && number(property.getValue());
	}

	private static boolean number(Object value) {
		return value instanceof Number || value instanceof String && !((String) value).trim().isEmpty()
		        && ((String) value).trim().chars().allMatch(letter -> Character.isDigit(letter) || "+-.".indexOf(letter) >= 0);
	}

	private static boolean stored(String entity, String uuid) { return found(UUID, entity, uuid); }

	private static boolean found(String property, String entity, String value) {
		return !query("select x.uuid from " + entity + " x where x." + property + " = :value", String.class).setParameter("value", value).setMaxResults(1).list().isEmpty();
	}

	/** Changes nothing, and does not make Hibernate write what is open. */
	private static <T> Query<T> query(String hql, Class<T> type) {
		return Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession().createQuery(hql, type)
		        .setHibernateFlushMode(FlushMode.MANUAL);
	}
}

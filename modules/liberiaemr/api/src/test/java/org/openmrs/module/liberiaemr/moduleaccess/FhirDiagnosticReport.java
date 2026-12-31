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

import java.util.HashSet;
import java.util.Set;
import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.Id;
import javax.persistence.JoinColumn;
import javax.persistence.JoinTable;
import javax.persistence.ManyToOne;
import javax.persistence.OneToMany;
import javax.persistence.Table;
import org.openmrs.BaseOpenmrsObject;
import org.openmrs.Encounter;
import org.openmrs.Obs;
import org.openmrs.Order;

/** As much of the entity of the FHIR module as the read decision needs, under the same name. The tests run without FHIR. */
@Entity
@Table(name = "fhir_diagnostic_report")
public class FhirDiagnosticReport extends BaseOpenmrsObject {
	@Id
	@Column(name = "diagnostic_report_id")
	private Integer id;
	@ManyToOne
	@JoinColumn(name = "encounter_id")
	private Encounter encounter;
	@OneToMany
	@JoinTable(name = "fhir_diagnostic_report_results", joinColumns = @JoinColumn(name = "diagnostic_report_id"), inverseJoinColumns = @JoinColumn(name = "obs_id"))
	private Set<Obs> results = new HashSet<>();
	@OneToMany
	@JoinTable(name = "fhir_diagnostic_report_service_request", joinColumns = @JoinColumn(name = "diagnostic_report_id"), inverseJoinColumns = @JoinColumn(name = "order_id"))
	private Set<Order> orders = new HashSet<>();

	@Column(name = "conclusion", length = 1024)
	private String conclusion;

	@Override
	public Integer getId() { return id; }

	@Override
	public void setId(Integer id) { this.id = id; }

	public Encounter getEncounter() { return encounter; }

	public Set<Obs> getResults() { return results; }

	public Set<Order> getOrders() { return orders; }

	public String getConclusion() { return conclusion; }
}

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

import java.util.Date;
import javax.servlet.ServletContext;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.openmrs.module.Module;
import org.openmrs.module.ModuleClassLoader;
import org.openmrs.module.ModuleFactory;
import org.openmrs.module.web.WebModuleUtil;
import org.openmrs.module.web.filter.ModuleFilterDefinition;
import org.openmrs.module.web.filter.ModuleFilterMapping;

/**
 * The order of the response filters is fixed: ours are outside those of the REST and FHIR modules (ADR 0016).
 *
 * <p>OpenMRS puts the filters of the module that starts last on the outside. At start-up, config.xml settles
 * that: this module requires or is aware of the other two, so it starts after them. It does not settle a
 * module that an administrator starts again while the server runs. This check does.
 */
public final class FilterOrder {
	static final String MESSAGE = "Records are not available, because the server's modules did not start in the "
	        + "right order. An administrator has to restart the server.";
	private static final Log log = LogFactory.getLog(FilterOrder.class);
	private static final String OURS = "noStoreFilter";
	private static volatile String note;
	/** The filter that ours could not be moved past. It is not tried again for each request. */
	private static volatile String stuckBehind;

	private FilterOrder() { }

	/**
	 * Whether our filters are outside. If not, they are moved there, and that is logged as an error.
	 * False when they could not be moved.
	 */
	static boolean ensure(ServletContext context) {
		String first = before(WebModuleUtil.getFilterMappings());
		return first == null || (!first.equals(stuckBehind) && move(context));
	}

	/** For an administrator: what was wrong since the server started, or null. */
	public static String note() { return note; }

	private static synchronized boolean move(ServletContext context) {
		String first = before(WebModuleUtil.getFilterMappings());
		// Another request moved them while this one waited.
		if (first == null) { return true; }
		if (first.equals(stuckBehind)) { return false; }
		String found = "The module filter '" + first + "' ran before those of this module";
		try {
			Module module = ours();
			// Before the old ones go, so that they stay if the new ones cannot be made.
			ModuleClassLoader loader = ModuleFactory.getModuleClassLoader(module);
			for (ModuleFilterDefinition filter : ModuleFilterDefinition.retrieveFilterDefinitions(module)) {
				loader.loadClass(filter.getFilterClass());
			}
			WebModuleUtil.unloadFilters(module);
			WebModuleUtil.loadFilters(module, context);
			if (before(WebModuleUtil.getFilterMappings()) == null) {
				note = found + ", because a module was started again. The order was corrected on " + new Date();
				log.error(note);
				return true;
			}
		}
		catch (ClassNotFoundException | RuntimeException e) {
			log.error("The filters of this module could not be moved", e);
		}
		stuckBehind = first;
		note = found + ", and the order could not be corrected. Records are refused until the server is restarted";
		log.error(note);
		return false;
	}

	private static Module ours() {
		for (ModuleFilterMapping mapping : WebModuleUtil.getFilterMappings()) {
			if (OURS.equals(mapping.getFilterName())) { return mapping.getModule(); }
		}
		throw new IllegalStateException("The filters of this module are not registered");
	}

	/** The first filter of another module that runs before ours and that serves records, or null. */
	static String before(Iterable<ModuleFilterMapping> mappings) {
		for (ModuleFilterMapping mapping : mappings) {
			if (OURS.equals(mapping.getFilterName())) { return null; }
			for (String pattern : mapping.getUrlPatterns()) {
				if (pattern.contains("fhir2") || pattern.contains("/ws/")) { return mapping.getFilterName(); }
			}
		}
		return null;
	}
}

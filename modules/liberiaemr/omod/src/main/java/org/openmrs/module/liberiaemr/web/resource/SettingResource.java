/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.web.resource;

import java.util.ArrayList;
import java.util.List;
import org.openmrs.GlobalProperty;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.audit.AuditLogRedaction;
import org.openmrs.module.webservices.rest.web.RequestContext;
import org.openmrs.module.webservices.rest.web.RestConstants;
import org.openmrs.module.webservices.rest.web.annotation.Resource;
import org.openmrs.module.webservices.rest.web.resource.api.PageableResult;
import org.openmrs.module.webservices.rest.web.resource.impl.NeedsPaging;
import org.openmrs.module.webservices.rest.web.v1_0.resource.openmrs1_9.SystemSettingResource1_9;
import org.openmrs.util.OpenmrsConstants;
import org.openmrs.util.PrivilegeConstants;

/**
 * The settings resource of webservices.rest, which this one replaces through its lower order. The only difference is
 * that a setting with a credential (by the names that the audit log goes by, and the implementation id) is for a user with Manage Global
 * Properties. The server's own code reads settings through the service, as before.
 */
@Resource(name = RestConstants.VERSION_1 + "/systemsetting", supportedClass = GlobalProperty.class, order = 1, supportedOpenmrsVersions = {
        "1.9.* - 9.*" })
public class SettingResource extends SystemSettingResource1_9 {

	@Override
	public GlobalProperty getByUniqueId(String uuid) {
		GlobalProperty setting = super.getByUniqueId(uuid);
		return setting == null || readable(setting) ? setting : null;
	}

	@Override
	protected NeedsPaging<GlobalProperty> doGetAll(RequestContext context) {
		return new NeedsPaging<>(readable(Context.getAdministrationService().getAllGlobalProperties()), context);
	}

	@Override
	protected PageableResult doSearch(RequestContext context) {
		return new NeedsPaging<>(readable(Context.getAdministrationService().getGlobalPropertiesByPrefix(context.getParameter("q"))), context);
	}

	private static List<GlobalProperty> readable(List<GlobalProperty> settings) {
		List<GlobalProperty> readable = new ArrayList<>();
		for (GlobalProperty setting : settings) {
			if (readable(setting)) { readable.add(setting); }
		}
		return readable;
	}

	private static boolean readable(GlobalProperty setting) {
		// The implementation id is stored with its pass phrase.
		boolean credential = AuditLogRedaction.isSecretName(setting.getProperty())
		        || OpenmrsConstants.GLOBAL_PROPERTY_IMPLEMENTATION_ID.equalsIgnoreCase(setting.getProperty());
		return !credential || Context.hasPrivilege(PrivilegeConstants.MANAGE_GLOBAL_PROPERTIES);
	}
}

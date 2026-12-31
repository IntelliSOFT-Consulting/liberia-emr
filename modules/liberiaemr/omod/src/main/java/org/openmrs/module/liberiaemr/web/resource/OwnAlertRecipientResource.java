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
import org.openmrs.module.liberiaemr.moduleaccess.OwnAlerts;
import org.openmrs.module.webservices.rest.web.RequestContext;
import org.openmrs.module.webservices.rest.web.annotation.SubResource;
import org.openmrs.module.webservices.rest.web.resource.api.PageableResult;
import org.openmrs.module.webservices.rest.web.resource.impl.NeedsPaging;
import org.openmrs.module.webservices.rest.web.response.ObjectNotFoundException;
import org.openmrs.module.webservices.rest.web.v1_0.resource.openmrs2_0.AlertRecipientResource2_0;
import org.openmrs.module.webservices.rest.web.v1_0.resource.openmrs2_0.AlertResource2_0;
import org.openmrs.notification.Alert;
import org.openmrs.notification.AlertRecipient;

/** The recipients of one alert, limited in the same way as in {@link OwnAlertResource}. */
@SubResource(parent = AlertResource2_0.class, path = "recipient", supportedClass = AlertRecipient.class, order = 1, supportedOpenmrsVersions = {
        "2.0.* - 9.*" })
public class OwnAlertRecipientResource extends AlertRecipientResource2_0 {

	@Override
	public AlertRecipient getByUniqueId(String uniqueId) {
		AlertRecipient recipient = super.getByUniqueId(uniqueId);
		return recipient == null || OwnAlerts.visibleRecipients(recipient.getAlert()).contains(recipient) ? recipient : null;
	}

	@Override
	public PageableResult doGetAll(Alert parent, RequestContext context) {
		if (parent == null) { throw new ObjectNotFoundException(); }
		return new NeedsPaging<>(new ArrayList<>(OwnAlerts.visibleRecipients(parent)), context);
	}
}

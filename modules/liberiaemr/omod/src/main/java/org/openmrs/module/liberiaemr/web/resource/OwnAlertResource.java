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

import java.util.Set;
import org.openmrs.module.liberiaemr.moduleaccess.OwnAlerts;
import org.openmrs.module.webservices.rest.web.RestConstants;
import org.openmrs.module.webservices.rest.web.annotation.PropertyGetter;
import org.openmrs.module.webservices.rest.web.annotation.Resource;
import org.openmrs.module.webservices.rest.web.v1_0.resource.openmrs2_0.AlertResource2_0;
import org.openmrs.notification.Alert;
import org.openmrs.notification.AlertRecipient;

/**
 * The alert resource of webservices.rest, which this one replaces through its lower order. The only difference is
 * that a user without Manage Alerts sees themself as the recipient. {@link OwnAlerts} decides which alerts are read.
 */
@Resource(name = RestConstants.VERSION_1 + "/alert", supportedClass = Alert.class, order = 1, supportedOpenmrsVersions = {
        "2.0.* - 9.*" })
public class OwnAlertResource extends AlertResource2_0 {

	@PropertyGetter("recipients")
	public static Set<AlertRecipient> getRecipients(Alert alert) { return OwnAlerts.visibleRecipients(alert); }
}

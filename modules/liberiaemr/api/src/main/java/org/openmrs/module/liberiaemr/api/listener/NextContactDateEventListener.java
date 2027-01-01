package org.openmrs.module.liberiaemr.api.listener;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.openmrs.Location;
import org.openmrs.Obs;
import org.openmrs.Patient;
import org.openmrs.module.appointments.model.AppointmentKind;
import org.openmrs.api.AdministrationService;
import org.openmrs.api.ObsService;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.Daemon;
import org.openmrs.module.appointments.model.Appointment;
import org.openmrs.module.appointments.model.AppointmentSearchRequest;
import org.openmrs.module.appointments.model.AppointmentServiceDefinition;
import org.openmrs.module.appointments.model.AppointmentStatus;
import org.openmrs.module.appointments.service.AppointmentServiceDefinitionService;
import org.openmrs.module.appointments.service.AppointmentsService;
import org.openmrs.event.EventListener;
import org.openmrs.module.liberiaemr.LiberiaEMRActivator;
import org.openmrs.util.OpenmrsUtil;
import org.springframework.stereotype.Component;

import javax.jms.MapMessage;
import javax.jms.Message;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

@Component
public class NextContactDateEventListener implements EventListener {

	/** The tag of the locations that the appointments form offers. */
	private static final String APPOINTMENT_LOCATION_TAG = "Appointment Location";

	/** A JSON object: encounter type UUID to the UUID of the appointment service its forms book. */
	static final String GP_SERVICE_BY_ENCOUNTER_TYPE = "liberiaemr.appointmentServiceByEncounterType";

	private static final Log log = LogFactory.getLog(NextContactDateEventListener.class);

	private static final ObjectMapper JSON = new ObjectMapper();

	@Override
	public void onMessage(final Message message) {
		// The Event module calls listeners on a background (daemon) thread with no
		// authenticated OpenMRS session. Use Daemon.runInDaemonThread() — which requires
		// a DaemonToken supplied to the Activator — to open a privileged internal session
		// without any username/password credentials.
		Daemon.runInDaemonThread(() -> {
			try {
				if (message instanceof MapMessage) {
					MapMessage mapMessage = (MapMessage) message;
					String uuid = mapMessage.getString("uuid");
					if (uuid != null) {
						processObservation(uuid);
					}
				}
			}
			catch (Exception e) {
				log.error("Error processing event message in NextContactDateEventListener", e);
			}
		}, LiberiaEMRActivator.getDaemonToken());
	}

	private void processObservation(String obsUuid) {
		ObsService obsService = Context.getObsService();
		Obs obs = obsService.getObsByUuid(obsUuid);

		if (obs == null || obs.getConcept() == null || obs.getValueDatetime() == null || obs.isVoided()) {
			return;
		}

		AdministrationService adminService = Context.getAdministrationService();
		String targetConceptUuid = adminService.getGlobalProperty("liberiaemr.nextContactDateConceptUuid");

		if (targetConceptUuid == null || targetConceptUuid.trim().isEmpty()) {
			log.warn("Global property 'liberiaemr.nextContactDateConceptUuid' is not set. Skipping appointment auto-scheduling.");
			return;
		}

		if (targetConceptUuid.equals(obs.getConcept().getUuid())) {
			log.info("Intercepted Next Contact Date Observation creation for patient: " + obs.getPerson().getUuid());

			AppointmentsService appointmentsService = Context.getService(AppointmentsService.class);
			AppointmentServiceDefinitionService definitionService = Context
			        .getService(AppointmentServiceDefinitionService.class);

			String defaultAppointmentServiceUuid = adminService.getGlobalProperty(
			    "liberiaemr.defaultAppointmentServiceUuid", "");
			AppointmentServiceDefinition serviceDefinition = null;
			if (!defaultAppointmentServiceUuid.isEmpty()) {
				serviceDefinition = definitionService.getAppointmentServiceByUuid(defaultAppointmentServiceUuid);
				if (serviceDefinition == null) {
					log.warn("liberiaemr.defaultAppointmentServiceUuid is set to '" + defaultAppointmentServiceUuid
					        + "' but no appointment service was found with that UUID. Skipping appointment creation.");
					return;
				}
			} else {
				log.warn("liberiaemr.defaultAppointmentServiceUuid is not configured. Skipping appointment creation.");
				return;
			}

			Patient patient = obs.getPerson().isPatient()
			        ? Context.getPatientService().getPatient(obs.getPerson().getPersonId())
			        : null;
			if (patient == null) {
				log.error("Cannot create appointment: Observation person is not a patient.");
				return;
			}

			Map<String, String> services = parseServices(adminService.getGlobalProperty(GP_SERVICE_BY_ENCOUNTER_TYPE));
			AppointmentServiceDefinition own = ownService(obs, services, serviceDefinition, definitionService);
			bookOrMove(obs, patient, own, serviceDefinition, appointmentsService,
			    start -> othersInDefault(obs, start, services, defaultAppointmentServiceUuid,
			        obsService.getObservationsByPersonAndConcept(patient, obs.getConcept())));
		}
	}

	/** An unreadable setting is an empty one: every form then books the default service. */
	static Map<String, String> parseServices(String json) {
		if (json == null || json.trim().isEmpty()) {
			return Collections.emptyMap();
		}
		Map<String, String> services = new HashMap<>();
		try {
			JsonNode root = JSON.readTree(json);
			if (root == null || !root.isObject()) {
				throw new IllegalArgumentException("not a JSON object");
			}
			for (Iterator<Map.Entry<String, JsonNode>> fields = root.fields(); fields.hasNext();) {
				Map.Entry<String, JsonNode> field = fields.next();
				services.put(field.getKey(), field.getValue().asText());
			}
		}
		catch (Exception e) {
			log.error(GP_SERVICE_BY_ENCOUNTER_TYPE + " cannot be read. Forms book the default service.", e);
			return Collections.emptyMap();
		}
		return services;
	}

	private static String mappedService(Obs obs, Map<String, String> services) {
		return obs.getEncounter() == null || obs.getEncounter().getEncounterType() == null ? null
		        : services.get(obs.getEncounter().getEncounterType().getUuid());
	}

	/** The service of the form's encounter type, or the default one when there is none that is active. */
	static AppointmentServiceDefinition ownService(Obs obs, Map<String, String> services,
	        AppointmentServiceDefinition defaultService, AppointmentServiceDefinitionService definitionService) {
		String uuid = mappedService(obs, services);
		if (uuid == null || uuid.equals(defaultService.getUuid())) {
			return defaultService;
		}
		AppointmentServiceDefinition own = definitionService.getAppointmentServiceByUuid(uuid);
		if (own == null || Boolean.TRUE.equals(own.getVoided())) {
			log.warn(GP_SERVICE_BY_ENCOUNTER_TYPE + " names '" + uuid
			        + "', which is not an active appointment service. Booking the default service.");
			return defaultService;
		}
		return own;
	}

	/** How many other forms of this client have the same next-visit date and book the default service. */
	static int othersInDefault(Obs obs, Date start, Map<String, String> services, String defaultServiceUuid,
	        List<Obs> nextVisitDates) {
		int others = 0;
		for (Obs other : nextVisitDates) {
			if (Boolean.TRUE.equals(other.getVoided()) || other.getValueDatetime() == null
			        || OpenmrsUtil.nullSafeEquals(other.getUuid(), obs.getUuid())
			        || appointmentStart(other.getValueDatetime()).getTime() != start.getTime()) {
				continue;
			}
			String service = mappedService(other, services);
			if (service == null || service.equals(defaultServiceUuid)) {
				others++;
			}
		}
		return others;
	}

	/**
	 * Books the next visit. Editing a saved date reaches this listener as a new observation, because
	 * core voids the old one and saves a replacement that points back to it. The appointment booked
	 * for the old date is then moved, so that the client does not keep both. It is moved only while
	 * it is still Scheduled: one that was attended, missed or cancelled is history and stays.
	 * <p>
	 * Forms booked the default service before they had their own. Such an appointment is moved too, and
	 * gets the form's service with its new date, unless it can belong to another form.
	 *
	 * @param othersInDefault how many other forms booked the default service for a given start
	 */
	static void bookOrMove(Obs obs, Patient patient, AppointmentServiceDefinition serviceDefinition,
	        AppointmentServiceDefinition defaultService, AppointmentsService appointmentsService,
	        ToIntFunction<Date> othersInDefault) {
		Date startDate = appointmentStart(obs.getValueDatetime());
		Appointment appointment = null;

		Obs previous = obs.getPreviousVersion();
		// Merging two records also saves each observation again, for the other person. The appointment
		// stays on the merged-away record, which the module no longer shows, so it is booked anew.
		if (previous != null && previous.getValueDatetime() != null
		        && OpenmrsUtil.nullSafeEquals(previous.getPerson(), obs.getPerson())) {
			Date previousStart = appointmentStart(previous.getValueDatetime());
			if (previousStart.getTime() == startDate.getTime()) {
				// Something other than the date was edited; the date is already booked.
				return;
			}
			List<Appointment> own = findScheduled(patient, serviceDefinition, previousStart, appointmentsService);
			if (!own.isEmpty()) {
				appointment = own.get(0);
			} else if (!serviceDefinition.getUuid().equals(defaultService.getUuid())) {
				List<Appointment> earlier = findScheduled(patient, defaultService, previousStart, appointmentsService);
				if (earlier.size() > othersInDefault.applyAsInt(previousStart)) {
					appointment = earlier.get(0);
					appointment.setService(serviceDefinition);
					// A service type belongs to one service.
					appointment.setServiceType(null);
				}
			}
		}

		boolean moved = appointment != null;
		if (!moved) {
			if (startDate.before(OpenmrsUtil.firstSecondOfDay(new Date()))) {
				// An old form entered late, or old forms on a merged record: there is no visit to plan.
				return;
			}
			appointment = new Appointment();
			appointment.setPatient(patient);
			appointment.setStatus(AppointmentStatus.Scheduled);
			appointment.setAppointmentKind(AppointmentKind.Scheduled);
			appointment.setService(serviceDefinition);

			// The encounter's location, unless clients are not booked there, such as an inpatient ward.
			// Then it stays blank for staff to fill in: a facility can have several clinics.
			Location location = obs.getEncounter() == null ? null : obs.getEncounter().getLocation();
			if (location != null && location.hasTag(APPOINTMENT_LOCATION_TAG)) {
				appointment.setLocation(location);
			}
		}

		appointment.setStartDateTime(startDate);
		// 30 minute duration
		appointment.setEndDateTime(new Date(startDate.getTime() + 30 * 60 * 1000));

		appointmentsService.validateAndSave(appointment);
		log.info("Successfully " + (moved ? "moved" : "created") + " appointment for patient: " + patient.getUuid()
		        + " on " + startDate);
	}

	/** If the time is exactly midnight (common for date-only pickers), the appointment is at 8:00 AM. */
	private static Date appointmentStart(Date nextContactDate) {
		Calendar cal = Calendar.getInstance();
		cal.setTime(nextContactDate);
		if (cal.get(Calendar.HOUR_OF_DAY) == 0 && cal.get(Calendar.MINUTE) == 0) {
			cal.set(Calendar.HOUR_OF_DAY, 8);
		}
		return cal.getTime();
	}

	private static List<Appointment> findScheduled(Patient patient, AppointmentServiceDefinition serviceDefinition,
	        Date start, AppointmentsService appointmentsService) {
		AppointmentSearchRequest request = new AppointmentSearchRequest();
		request.setPatientUuid(patient.getUuid());
		request.setStartDate(start);
		request.setEndDate(start);
		request.setStatus(AppointmentStatus.Scheduled);
		List<Appointment> found = new ArrayList<>();
		for (Appointment candidate : appointmentsService.search(request)) {
			if (candidate.getService() != null
			        && serviceDefinition.getUuid().equals(candidate.getService().getUuid())) {
				found.add(candidate);
			}
		}
		return found;
	}
}

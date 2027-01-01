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
import org.openmrs.module.liberiaemr.reminders.AppointmentCleanup;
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
import java.util.function.Function;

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
						processObservation(uuid, mapMessage.getString("action"));
					}
				}
			}
			catch (Exception e) {
				log.error("Error processing event message in NextContactDateEventListener", e);
			}
		}, LiberiaEMRActivator.getDaemonToken());
	}

	private void processObservation(String obsUuid, String action) {
		ObsService obsService = Context.getObsService();
		Obs obs = obsService.getObsByUuid(obsUuid);

		if (obs == null || obs.getConcept() == null || obs.getValueDatetime() == null) {
			return;
		}

		AdministrationService adminService = Context.getAdministrationService();
		String targetConceptUuid = adminService.getGlobalProperty("liberiaemr.nextContactDateConceptUuid");

		if (targetConceptUuid == null || targetConceptUuid.trim().isEmpty()) {
			log.warn("Global property 'liberiaemr.nextContactDateConceptUuid' is not set. Skipping appointment auto-scheduling.");
			return;
		}

		if (targetConceptUuid.equals(obs.getConcept().getUuid())) {
			synchronized (AppointmentCleanup.BOOKING) {
				// What was read before waiting may be old.
				Context.clearSession();
				processNextVisitDate(obsService.getObsByUuid(obsUuid), action, adminService, obsService);
			}
		}
	}

	private void processNextVisitDate(Obs obs, String action, AdministrationService adminService, ObsService obsService) {
		boolean removed = "VOIDED".equals(action);
		// A later event tells about the later state.
		if (obs != null && Boolean.TRUE.equals(obs.getVoided()) == removed) {
			log.info("Intercepted Next Contact Date Observation (" + action + ") for patient: " + obs.getPerson().getUuid());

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
			List<Obs> dates = obsService.getObservationsByPersonAndConcept(patient, obs.getConcept());
			AppointmentServiceDefinition byDefault = serviceDefinition;
			Booked booked = new Booked(obs, patient, own, byDefault, dates,
			        other -> ownService(other, services, byDefault, definitionService), appointmentsService);
			if (removed) {
				cancelRemoved(booked);
				return;
			}
			if ("UNVOIDED".equals(action)) {
				restore(booked);
				return;
			}
			if (obs.getPreviousVersion() == null
			        && !booked.spare(appointmentStart(obs.getValueDatetime())).isEmpty()) {
				// The date was removed from a form and entered again: its appointment is still there.
				return;
			}
			bookOrMove(booked);
		}
	}

	/**
	 * The appointments that forms made for one client, compared with the dates that the client's forms still hold.
	 * Forms book as the daemon user, so a booking by hand is never among them.
	 */
	static final class Booked {

		final Obs obs;

		private final Patient patient;

		private final AppointmentServiceDefinition own;

		private final AppointmentServiceDefinition byDefault;

		/** The client's next-visit dates that are not voided. */
		private final List<Obs> dates;

		private final Function<Obs, AppointmentServiceDefinition> serviceOf;

		final AppointmentsService appointmentsService;

		Booked(Obs obs, Patient patient, AppointmentServiceDefinition own, AppointmentServiceDefinition byDefault,
		    List<Obs> dates, Function<Obs, AppointmentServiceDefinition> serviceOf, AppointmentsService appointmentsService) {
			this.obs = obs;
			this.patient = patient;
			this.own = own;
			this.byDefault = byDefault;
			this.dates = dates;
			this.serviceOf = serviceOf;
			this.appointmentsService = appointmentsService;
		}

		/** An edit saves a new date that points back to the old one, maybe over several versions. */
		boolean isReplaced() {
			for (Obs date : dates) {
				for (Obs version = date.getPreviousVersion(); version != null; version = version.getPreviousVersion()) {
					if (OpenmrsUtil.nullSafeEquals(version.getUuid(), obs.getUuid())) {
						return true;
					}
				}
			}
			return false;
		}

		/** What forms made for this start and service, whatever became of it. */
		List<Appointment> made(Date start, AppointmentServiceDefinition service) {
			List<Appointment> made = new ArrayList<>();
			for (Appointment appointment : find(patient, service, start, appointmentsService)) {
				if (appointment.getCreator() != null && Daemon.isDaemonUser(appointment.getCreator())) {
					made.add(appointment);
				}
			}
			return made;
		}

		/**
		 * @return appointments made for this start, not cancelled, of a service with more of them than other forms
		 *         need; empty when every one of them can be another form's
		 */
		List<Appointment> spare(Date start) {
			List<Appointment> ofOwn = notCancelled(made(start, own));
			boolean same = own.getUuid().equals(byDefault.getUuid());
			// Forms booked the default service before they had their own.
			List<Appointment> ofDefault = same ? new ArrayList<>() : notCancelled(made(start, byDefault));
			int needOwn = 0;
			int needDefault = 0;
			for (Obs other : dates) {
				if (other.getValueDatetime() == null || OpenmrsUtil.nullSafeEquals(other.getUuid(), obs.getUuid())
				        || appointmentStart(other.getValueDatetime()).getTime() != start.getTime()) {
					continue;
				}
				String service = serviceOf.apply(other).getUuid();
				if (service.equals(own.getUuid())) {
					needOwn++;
				} else if (service.equals(byDefault.getUuid())) {
					needDefault++;
				}
			}
			if (ofOwn.size() + ofDefault.size() <= needOwn + needDefault) {
				return Collections.emptyList();
			}
			return ofOwn.size() > needOwn ? ofOwn
			        : ofDefault.size() > needDefault ? ofDefault : Collections.<Appointment> emptyList();
		}

		private static List<Appointment> notCancelled(List<Appointment> appointments) {
			appointments.removeIf(appointment -> appointment.getStatus() == AppointmentStatus.Cancelled);
			return appointments;
		}
	}

	/** The version of a date before this one. Merging two records also saves a date anew, for the other person. */
	private static Obs earlier(Obs date) {
		Obs earlier = date.getPreviousVersion();
		return earlier != null && OpenmrsUtil.nullSafeEquals(earlier.getPerson(), date.getPerson()) ? earlier : null;
	}

	/**
	 * The date was cleared, or its form deleted: cancels the appointment that the form made, if it is still
	 * Scheduled. If a person changed it last, it stays: staff have made it their own. An edit also voids the old
	 * date; then the new date moves the appointment, and nothing is done here.
	 */
	static void cancelRemoved(Booked booked) {
		if (booked.isReplaced()) {
			return;
		}
		// Normally at the date itself. At an earlier version's when the form was deleted before its edit was handled.
		for (Obs version = booked.obs; version != null; version = earlier(version)) {
			List<Appointment> spare = version.getValueDatetime() == null ? Collections.<Appointment> emptyList()
			        : booked.spare(appointmentStart(version.getValueDatetime()));
			for (Appointment appointment : spare) {
				if (appointment.getStatus() == AppointmentStatus.Scheduled
				        && AppointmentCleanup.isLastChangedBySystem(appointment)) {
					booked.appointmentsService.changeStatus(appointment, AppointmentStatus.Cancelled.name(), new Date());
					log.info("Cancelled an appointment whose next-visit date was removed");
					return;
				}
			}
			if (!spare.isEmpty()) {
				return;
			}
		}
	}

	/**
	 * The form was restored: so is its appointment, if it was cancelled here, and not by staff or by the
	 * appointment clean-up, and its day is not over. It stays the same appointment, so that its client is not
	 * reminded a second time.
	 */
	static void restore(Booked booked) {
		Date start = appointmentStart(booked.obs.getValueDatetime());
		if (booked.isReplaced() || start.before(OpenmrsUtil.firstSecondOfDay(new Date()))
		        || !booked.spare(start).isEmpty()) {
			return;
		}
		List<Appointment> made = booked.made(start, booked.own);
		if (!booked.own.getUuid().equals(booked.byDefault.getUuid())) {
			made.addAll(booked.made(start, booked.byDefault));
		}
		for (Appointment appointment : made) {
			if (appointment.getStatus() == AppointmentStatus.Cancelled && appointment.getChangedBy() != null
			        && AppointmentCleanup.isLastChangedBySystem(appointment)
			        && !AppointmentCleanup.isCancelledHere(appointment)) {
				booked.appointmentsService.changeStatus(appointment, AppointmentStatus.Scheduled.name(), new Date());
				log.info("Restored the appointment of a restored next-visit date");
				return;
			}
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

	/**
	 * Books the next visit. Editing a saved date reaches this listener as a new observation, because
	 * core voids the old one and saves a replacement that points back to it. The appointment booked
	 * for the old date is then moved, so that the client does not keep both. It is moved only while
	 * it is still Scheduled: one that was attended, missed or cancelled is history and stays.
	 * <p>
	 * When a date is edited twice in a row, the event of the first edit finds its date voided and does nothing. So
	 * the appointment can still be at any earlier version of the date. One that another form needs is never taken.
	 * <p>
	 * Forms booked the default service before they had their own. Such an appointment is moved too, and
	 * gets the form's service with its new date.
	 */
	static void bookOrMove(Booked booked) {
		Obs obs = booked.obs;
		Date startDate = appointmentStart(obs.getValueDatetime());
		Appointment appointment = null;

		// After a merge the appointment stays on the merged-away record, which the module no longer shows, so it is
		// booked anew: see earlier().
		Obs previous = earlier(obs);
		for (Obs version = previous; version != null && appointment == null; version = earlier(version)) {
			if (version.getValueDatetime() == null) {
				continue;
			}
			Date start = appointmentStart(version.getValueDatetime());
			List<Appointment> spare = booked.spare(start);
			if (!spare.isEmpty() && start.getTime() == startDate.getTime()) {
				// Something other than the date was edited, or the date was changed back: it is already booked.
				return;
			}
			for (Appointment candidate : spare) {
				if (candidate.getStatus() == AppointmentStatus.Scheduled) {
					appointment = candidate;
					break;
				}
			}
			if (!spare.isEmpty()) {
				break;
			}
		}
		if (appointment == null && previous != null && previous.getValueDatetime() != null
		        && appointmentStart(previous.getValueDatetime()).getTime() == startDate.getTime()) {
			// The date was not edited, and staff moved or cancelled its appointment.
			return;
		}

		boolean moved = appointment != null;
		if (moved && !booked.own.getUuid().equals(appointment.getService().getUuid())) {
			appointment.setService(booked.own);
			// A service type belongs to one service.
			appointment.setServiceType(null);
		}
		if (!moved) {
			if (startDate.before(OpenmrsUtil.firstSecondOfDay(new Date()))) {
				// An old form entered late, or old forms on a merged record: there is no visit to plan.
				return;
			}
			appointment = new Appointment();
			appointment.setPatient(booked.patient);
			appointment.setStatus(AppointmentStatus.Scheduled);
			appointment.setAppointmentKind(AppointmentKind.Scheduled);
			appointment.setService(booked.own);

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

		booked.appointmentsService.validateAndSave(appointment);
		log.info("Successfully " + (moved ? "moved" : "created") + " appointment for patient: " + booked.patient.getUuid()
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

	/** With any status. */
	private static List<Appointment> find(Patient patient, AppointmentServiceDefinition serviceDefinition, Date start,
	        AppointmentsService appointmentsService) {
		AppointmentSearchRequest request = new AppointmentSearchRequest();
		request.setPatientUuid(patient.getUuid());
		request.setStartDate(start);
		request.setEndDate(start);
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

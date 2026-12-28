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

import java.util.Calendar;
import java.util.Date;

@Component
public class NextContactDateEventListener implements EventListener {

	/** The tag of the locations that the appointments form offers. */
	private static final String APPOINTMENT_LOCATION_TAG = "Appointment Location";

	private static final Log log = LogFactory.getLog(NextContactDateEventListener.class);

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

			bookOrMove(obs, patient, serviceDefinition, appointmentsService);
		}
	}

	/**
	 * Books the next visit. Editing a saved date reaches this listener as a new observation, because
	 * core voids the old one and saves a replacement that points back to it. The appointment booked
	 * for the old date is then moved, so that the client does not keep both. It is moved only while
	 * it is still Scheduled: one that was attended, missed or cancelled is history and stays.
	 */
	static void bookOrMove(Obs obs, Patient patient, AppointmentServiceDefinition serviceDefinition,
	        AppointmentsService appointmentsService) {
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
			appointment = findScheduled(patient, serviceDefinition, previousStart, appointmentsService);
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

	private static Appointment findScheduled(Patient patient, AppointmentServiceDefinition serviceDefinition, Date start,
	        AppointmentsService appointmentsService) {
		AppointmentSearchRequest request = new AppointmentSearchRequest();
		request.setPatientUuid(patient.getUuid());
		request.setStartDate(start);
		request.setEndDate(start);
		request.setStatus(AppointmentStatus.Scheduled);
		for (Appointment candidate : appointmentsService.search(request)) {
			if (candidate.getService() != null
			        && serviceDefinition.getUuid().equals(candidate.getService().getUuid())) {
				return candidate;
			}
		}
		return null;
	}
}

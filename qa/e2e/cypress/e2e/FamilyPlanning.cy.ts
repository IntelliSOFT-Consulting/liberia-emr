import { loginWithSession } from '../support/session';
import { faker, liberiaPhoneNumber, randomAdultBirthdateParts } from '../support/faker';
import RegistrationPage from '../pages/Registration';
import VisitPage from '../pages/visit';
import FamilyPlanningFormPage from '../pages/familyPlanningForm';

const registrationPage = new RegistrationPage();
const visitPage = new VisitPage();
const familyPlanningForm = new FamilyPlanningFormPage();

const registerPatientWithVisit = () => {
    registrationPage.visitPage();
    registrationPage.fillRequiredFields({
        firstName: faker.person.firstName(),
        familyName: faker.person.lastName(),
        sex: 'female',
        birthdate: randomAdultBirthdateParts(16, 35),
        phoneNumber: liberiaPhoneNumber()
    });
    registrationPage.clickRegisterPatient();
    cy.url({ timeout: 100000 }).should('include', '/openmrs/spa/patient/');
    cy.get('[data-extension-slot-name="patient-chart-summary-dashboard-slot"]', { timeout: 30000 })
        .should('be.visible');
    visitPage.startVisit();
};

describe('Family Planning form', () => {
    beforeEach(() => {
        loginWithSession();
        registerPatientWithVisit();
        familyPlanningForm.openClinicalForms();
        familyPlanningForm.selectForm();
    });

    // Not yet written: should assert the initial form state (default-visible sections and
    // questions, hidden conditional fields, required markers) before any answer is given.
    it.skip('validates the initial Family Planning form contract', () => {});

    it('blocks saving for each independently missing required answer', () => {
        cy.intercept('POST', '**/ws/rest/v1/encounter**').as('saveFamilyPlanning');

        familyPlanningForm.selectCounsellingDone('Yes');
        familyPlanningForm.selectPurposeForCommodities();
        familyPlanningForm.verifyRequiredFieldBlocksSave('familyPlanningClientType');

        familyPlanningForm.reopenForm();
        familyPlanningForm.selectClientType('New Family Planning Client');
        cy.get('input[id^="purposeOfVisit-"]').should('not.exist');
        familyPlanningForm.verifyRequiredFieldBlocksSave('counsellingDone');

        familyPlanningForm.reopenForm();
        familyPlanningForm.selectClientType('New Family Planning Client');
        familyPlanningForm.selectCounsellingDone('Yes');
        familyPlanningForm.verifyEmptyPurposeOfVisitBlocksSave();
    });

    it('hides downstream fields and saves when counselling is not done', () => {
        familyPlanningForm.selectClientType('New Family Planning Client');
        familyPlanningForm.selectCounsellingDone('No');
        familyPlanningForm.verifyCounsellingNoHidesDownstreamFields();
        familyPlanningForm.saveAndVerifyCounsellingNo('New Family Planning Client');

        familyPlanningForm.reopenForm();
        familyPlanningForm.selectClientType('Continuing Family Planning Client');
        familyPlanningForm.selectCounsellingDone('No');
        familyPlanningForm.verifyCounsellingNoHidesDownstreamFields();
        familyPlanningForm.saveAndVerifyCounsellingNo('Continuing Family Planning Client');
    });

    it('shows core fields for counselling Yes and blocks saving without purpose', () => {
        cy.intercept('POST', '**/ws/rest/v1/encounter**').as('saveFamilyPlanning');

        familyPlanningForm.selectClientType('New Family Planning Client');
        familyPlanningForm.selectCounsellingDone('Yes');
        familyPlanningForm.verifyCounsellingYesShowsCoreFields();
        familyPlanningForm.verifyEmptyPurposeOfVisitBlocksSave();
    });

    // LE-596: the page object's retry would hide the defect, so this uses none of it. The visit is
    // reopened three times because the sections used to vanish only on some of them.
    it('keeps Obstetric Profile and Method Record open while Counselling Done stays Yes', () => {
        [1, 2, 3].forEach((opening) => {
            cy.log(`Opening ${opening}`);
            familyPlanningForm.selectClientType('New Family Planning Client');
            familyPlanningForm.selectCounsellingYesOnce();
            familyPlanningForm.verifyCounselledSectionsStayRendered(5000);
            familyPlanningForm.selectPurposeForCommodities();
            familyPlanningForm.verifyCounselledSectionsStayRendered(5000);
            familyPlanningForm.setNumber('parity', '2');
            familyPlanningForm.verifyCounselledSectionsStayRendered(3000);
            cy.get('#parity').should('have.value', '2');
            if (opening < 3) {
                familyPlanningForm.reopenForm();
            }
        });
    });

    // Temporarily quarantined (LE-610): dispensed options missing in CI run 39611495493; revisit after deployment.
    Cypress._.times(3, (n) => it(`gates method-specific sections by chosen and dispensed method #${n}`, () => {
        familyPlanningForm.selectClientType('New Family Planning Client');
        familyPlanningForm.selectCounsellingDone('Yes');
        familyPlanningForm.verifyLamIsNotADispensedOption();
        familyPlanningForm.verifyChosenMethodSectionGates();
        familyPlanningForm.verifyDispensedImplantOpensImplantSections();
    }));

    // Temporarily quarantined: dropdown detaches during click in CI run 39038512933 (LE-568).
    Cypress._.times(3, (n) => it(`reveals the implant and Pregnancy sections when implants are dispensed with no chosen method #${n}`, () => {
        familyPlanningForm.selectClientType('New Family Planning Client');
        familyPlanningForm.selectCounsellingDone('Yes');
        familyPlanningForm.verifyImplantGatesWithoutChosenMethod();
    }));

    // Temporarily quarantined: parity detaches during typing in CI run 42183318787; re-enable after stabilizing the interaction.
    Cypress._.times(3, (n) => it(`submits a fully completed implant visit and persists every answered field #${n}`, () => {
        familyPlanningForm.completeAndSubmitImplantVisit();
    }));
});

describe('Family Planning form clinical decision support (one shared patient)', () => {
    let patientChartUrl: string;

    before(() => {
        loginWithSession();
        registerPatientWithVisit();
        cy.url().then((url) => {
            patientChartUrl = url;
        });
    });

    beforeEach(() => {
        loginWithSession();
        cy.visit(patientChartUrl);
        familyPlanningForm.openClinicalForms();
        familyPlanningForm.selectForm();
        familyPlanningForm.startCounselledVisit();
    });

    it('opens no method section for a chosen method, except LAM', () => {
        familyPlanningForm.verifyChosenMethodSectionGates();
    });

    it('opens the method sections from the dispensed method', () => {
        familyPlanningForm.verifyDispensedMethodSectionGates();
    });

    it('requires a past or present insertion date when an implant is inserted', () => {
        familyPlanningForm.verifyImplantInsertionDateRules();
    });

    it('ranks implant screening warnings and withholds clearance until all four are No', () => {
        familyPlanningForm.verifyImplantScreeningCombinations();
    });

    it('shows method-specific guidance after a negative pregnancy test with amenorrhea', () => {
        familyPlanningForm.verifyNegativePregnancyTestGuidance();
    });

    it('offers emergency contraception only within five days and rejects invalid day counts', () => {
        familyPlanningForm.verifyEmergencyContraceptionThresholds();
    });

    it('calculates a read-only repeat pregnancy test date and drops it when no longer applicable', () => {
        familyPlanningForm.verifyRepeatPregnancyTestDate();
    });

    it('evaluates LAM eligibility across amenorrhea, breastfeeding and six-month boundaries', () => {
        familyPlanningForm.verifyLamEligibilityCombinations();
    });
});

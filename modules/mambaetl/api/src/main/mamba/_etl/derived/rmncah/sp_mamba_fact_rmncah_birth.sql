-- mamba_fact_rmncah_birth: one row per baby recorded on `3. Third Stage of Labor and Delivery`
-- (LE-326). Serves RMNCAH-027 and NUT-019; later any live-birth denominator.
--
-- Rows, all on the MOTHER's chart:
--   baby_obs_id > 0   one live Baby Delivered Details group (Third Stage 1.3 on). Twins are two
--                     groups on one form, so two rows.
--   baby_obs_id = 0   a Third Stage form with no such group: every form of versions 1.0 to 1.2, which
--                     never asked the outcome. birth_outcome is NULL. It is NOT a live birth; a
--                     report must leave it out of both parts and may count it as missing.
-- A delivery with no Third Stage form has no row. The forms, episodes, location and voiding rules are
-- those of mamba_fact_rmncah_delivery, which this reads: a new Third Stage version must be added to
-- the list there and to the one below.
--
-- Columns:
--   encounter_datetime   the Third Stage form's time; compare periods against it
--   birth_time           time of day only: the form does not ask the date of birth
--   birth_outcome        'live' / 'fresh_stillbirth' / 'macerated_stillbirth' (CIEL 159917), or NULL
--                        when not recorded
--   is_breastfed_1h      Breastfed within 1 hour of birth: 1 / 0, or NULL when not answered
--   is_repeat            1 when the row must not be counted because another form of the same 42-day
--                        delivery episode has it: the same birth time, sex and weight on a later
--                        form (the later entry stands), or a form with no babies beside one that has
--                        them. Alike twins on ONE form are never repeats.
--
-- Rebuilt in full on every run, as the delivery fact is.
-- Runs in the ETL schema's context; mamba_source_db is replaced at runtime. Depends on
-- mamba_fact_rmncah_delivery, which runs first.

-- $BEGIN

CREATE TABLE IF NOT EXISTS mamba_fact_rmncah_birth
(
    encounter_id               INT           NOT NULL,
    baby_obs_id                INT           NOT NULL,
    visit_id                   INT           NULL,
    client_id                  INT           NOT NULL,
    person_key                 VARCHAR(46)   NOT NULL,
    encounter_datetime         DATETIME      NOT NULL,
    location_id                INT           NOT NULL,
    facility_location_id       INT           NULL,
    form_uuid                  CHAR(38)      NOT NULL,
    episode_start_encounter_id INT           NOT NULL,
    birth_time                 TIME          NULL,
    sex_uuid                   CHAR(38)      NULL,
    birth_weight_kg            DECIMAL(6, 3) NULL,
    birth_outcome              VARCHAR(20)   NULL,
    is_breastfed_1h            TINYINT(1)    NULL,
    is_repeat                  TINYINT(1)    NOT NULL,

    PRIMARY KEY (encounter_id, baby_obs_id),
    INDEX mamba_idx_client_id (client_id),
    INDEX mamba_idx_encounter_datetime (encounter_datetime),
    INDEX mamba_idx_location_id (location_id),
    INDEX mamba_idx_facility_location_id (facility_location_id)
);

TRUNCATE TABLE mamba_fact_rmncah_birth;

INSERT INTO mamba_fact_rmncah_birth (encounter_id, baby_obs_id, visit_id, client_id, person_key,
                                     encounter_datetime, location_id, facility_location_id, form_uuid,
                                     episode_start_encounter_id, birth_time, sex_uuid, birth_weight_kg,
                                     birth_outcome, is_breastfed_1h, is_repeat)
SELECT d.encounter_id,
       COALESCE(b.baby_obs_id, 0),
       d.visit_id,
       d.client_id,
       d.person_key,
       d.encounter_datetime,
       d.location_id,
       d.facility_location_id,
       d.form_uuid,
       d.episode_start_encounter_id,
       b.birth_time,
       b.sex_uuid,
       b.birth_weight_kg,
       CASE b.outcome_uuid
           WHEN '${var.concept.ciel.liveborn.uuid}' THEN 'live'
           WHEN '${var.concept.ciel.fresh-stillbirth.uuid}' THEN 'fresh_stillbirth'
           WHEN '${var.concept.ciel.macerated-stillbirth.uuid}' THEN 'macerated_stillbirth'
           END,
       CASE b.breastfed_uuid
           WHEN '${var.concept.ciel.yes.uuid}' THEN 1
           WHEN '${var.concept.ciel.no.uuid}' THEN 0
           END,
       CASE
           WHEN b.baby_obs_id IS NULL
               THEN MAX(b.baby_obs_id IS NOT NULL) OVER (PARTITION BY d.episode_start_encounter_id)
           WHEN b.birth_time IS NULL OR b.sex_uuid IS NULL OR b.birth_weight_kg IS NULL THEN 0
           WHEN d.encounter_id <> FIRST_VALUE(d.encounter_id) OVER (
               PARTITION BY d.episode_start_encounter_id, b.birth_time, b.sex_uuid, b.birth_weight_kg
               ORDER BY d.encounter_datetime DESC, d.encounter_id DESC) THEN 1
           ELSE 0 END
FROM mamba_fact_rmncah_delivery d
         LEFT JOIN
     (SELECT g.encounter_id,
             g.obs_id AS baby_obs_id,
             MAX(CASE WHEN q.uuid = '${var.concept.national.time-at-which-the-baby-was-delivered.uuid}'
                          THEN TIME(o.value_datetime) END)  AS birth_time,
             MAX(CASE WHEN q.uuid = '${var.concept.national.sex.uuid}' THEN a.uuid END) AS sex_uuid,
             MAX(CASE WHEN q.uuid = '${var.concept.ciel.birth-weight.uuid}' THEN o.value_numeric END) AS birth_weight_kg,
             SUBSTRING_INDEX(GROUP_CONCAT(CASE WHEN q.uuid = '${var.concept.ciel.birth-outcome.uuid}' THEN a.uuid END
                                          ORDER BY o.obs_datetime DESC, o.obs_id DESC SEPARATOR '|'), '|', 1) AS outcome_uuid,
             SUBSTRING_INDEX(GROUP_CONCAT(CASE WHEN q.uuid = '${var.concept.mch.breastfed-within-1-hour.uuid}' THEN a.uuid END
                                          ORDER BY o.obs_datetime DESC, o.obs_id DESC SEPARATOR '|'), '|', 1) AS breastfed_uuid
      FROM mamba_source_db.obs g
               INNER JOIN mamba_source_db.concept gq ON gq.concept_id = g.concept_id
               LEFT JOIN mamba_source_db.obs o ON o.obs_group_id = g.obs_id AND o.voided = 0
               LEFT JOIN mamba_source_db.concept q ON q.concept_id = o.concept_id
               LEFT JOIN mamba_source_db.concept a ON a.concept_id = o.value_coded
      WHERE g.voided = 0
        AND gq.uuid = '${var.concept.mch.baby-delivered.uuid}'
      GROUP BY g.encounter_id, g.obs_id) b ON b.encounter_id = d.encounter_id
WHERE d.form_uuid IN ('${var.form.third-stage-of-labor-and-delivery.uuid}',
                      '${var.form.3-third-stage-of-labor-and-delivery.v1-0.uuid}',
                      '${var.form.3-third-stage-of-labor-and-delivery.v1-1.uuid}',
                      '${var.form.3-third-stage-of-labor-and-delivery.v1-2.uuid}',
                      '${var.form.3-third-stage-of-labor-and-delivery.v1-3.uuid}');

-- $END

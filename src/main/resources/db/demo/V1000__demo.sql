-- Fictional campus used by the demo profile. Password for every account: Demo#Access1
-- Bcrypt cost 10. The matching hash is asserted by DemoPasswordHashTest.

INSERT INTO site (id, code, name, address, timezone)
VALUES (1, 'HFC', 'Helios Fabrication Campus', '12 Industry Park, Negev', 'Asia/Jerusalem');

INSERT INTO zone (id, site_id, code, name, sensitivity, escort_required) VALUES
    (1, 1, 'LOBBY', 'Main Lobby', 'PUBLIC', FALSE),
    (2, 1, 'PRODUCTION', 'Production Floor', 'CONTROLLED', FALSE),
    (3, 1, 'CLEANROOM', 'Clean Room', 'RESTRICTED', TRUE),
    (4, 1, 'DATA_HALL', 'Data Hall', 'CRITICAL', TRUE);

INSERT INTO person (id, person_type, full_name, email, phone, company, document_id, employee_number, department, job_title, active) VALUES
    (1, 'EMPLOYEE', 'Noa Bar', 'noa.bar@helios.example', '+972-50-100-0001', 'Helios Fabrication', NULL, 'E-1001', 'Security', 'Security Operations Manager', TRUE),
    (2, 'EMPLOYEE', 'Yossi Azulai', 'yossi.azulai@helios.example', '+972-50-100-0002', 'Helios Fabrication', NULL, 'E-1002', 'Security', 'Gate Supervisor', TRUE),
    (3, 'EMPLOYEE', 'Dana Levi', 'dana.levi@helios.example', '+972-50-100-0003', 'Helios Fabrication', NULL, 'E-1044', 'Process Engineering', 'Process Engineer', TRUE),
    (4, 'VISITOR', 'Omar Haddad', 'omar.haddad@levant-audit.example', '+972-52-200-0004', 'Levant Quality Audit', 'P448211', NULL, NULL, 'Lead Auditor', TRUE),
    (5, 'CONTRACTOR', 'Maya Cohen', 'maya.cohen@apex-facilities.example', '+972-54-200-0005', 'Apex Facilities', 'C902144', NULL, NULL, 'HVAC Technician', TRUE),
    (6, 'CONTRACTOR', 'Jonas Berg', 'jonas.berg@nordic-calibration.example', '+972-54-200-0006', 'Nordic Calibration', 'C771903', NULL, NULL, 'Calibration Engineer', TRUE),
    (7, 'VISITOR', 'Lina Farouk', 'lina.farouk@customer-office.example', '+972-52-200-0007', 'Helios Customer Office', 'P330198', NULL, NULL, 'Customer Representative', TRUE),
    (8, 'CONTRACTOR', 'Eli Peretz', 'eli.peretz@clean-systems.example', '+972-54-200-0008', 'Clean Systems Ltd', 'C615440', NULL, NULL, 'Cleanroom Technician', TRUE);

INSERT INTO app_user (id, username, password_hash, role, person_id, enabled) VALUES
    (1, 'admin', '$2a$10$N/k17E0ba5FaMUGRBpAfmOCt0S625UxBoE0kp.R29QTDZHah4Dtdm', 'ADMIN', NULL, TRUE),
    (2, 'manager', '$2a$10$N/k17E0ba5FaMUGRBpAfmOCt0S625UxBoE0kp.R29QTDZHah4Dtdm', 'SECURITY_MANAGER', 1, TRUE),
    (3, 'guard', '$2a$10$N/k17E0ba5FaMUGRBpAfmOCt0S625UxBoE0kp.R29QTDZHah4Dtdm', 'GUARD', 2, TRUE),
    (4, 'host', '$2a$10$N/k17E0ba5FaMUGRBpAfmOCt0S625UxBoE0kp.R29QTDZHah4Dtdm', 'HOST_EMPLOYEE', 3, TRUE);

INSERT INTO safety_training (id, person_id, training_code, completed_on, valid_until, certificate_ref) VALUES
    (1, 4, 'SITE_INDUCTION', current_date - 40, current_date + 325, 'IND-4401'),
    (2, 4, 'RESTRICTED_AREA', current_date - 40, current_date + 325, 'RST-4401'),
    (3, 5, 'SITE_INDUCTION', current_date - 400, current_date - 35, 'IND-OLD-5'),
    (4, 6, 'SITE_INDUCTION', current_date - 20, current_date + 345, 'IND-6601'),
    (5, 6, 'RESTRICTED_AREA', current_date - 20, current_date + 345, 'RST-6601'),
    (6, 7, 'SITE_INDUCTION', current_date - 10, current_date + 355, 'IND-7701'),
    (7, 8, 'SITE_INDUCTION', current_date - 15, current_date + 350, 'IND-8801'),
    (8, 8, 'RESTRICTED_AREA', current_date - 15, current_date + 350, 'RST-8801');

INSERT INTO permit (id, reference, site_id, subject_id, host_id, purpose, status, valid_from, valid_until, requested_by_id, decided_by_id, decided_at, decision_note) VALUES
    (1, 'PRM-2026-10001', 1, 4, 3, 'Quarterly supplier audit of the clean room', 'APPROVED',
        now() - interval '2 hours', now() + interval '6 hours', 4, 2, now() - interval '90 minutes',
        'Induction and restricted-area certificates cover the visit'),
    (2, 'PRM-2026-10002', 1, 5, 3, 'HVAC filter replacement on the production floor', 'REJECTED',
        now() + interval '1 day', now() + interval '1 day 8 hours', 4, 2, now() - interval '1 day',
        'SITE_INDUCTION expired; reschedule after renewal'),
    (3, 'PRM-2026-10003', 1, 6, 3, 'Calibrate particle counters in the clean room', 'REQUESTED',
        now() + interval '1 day', now() + interval '1 day 6 hours', 4, NULL, NULL, NULL),
    (4, 'PRM-2026-10004', 1, 7, 3, 'Customer line walk on the production floor', 'APPROVED',
        now() - interval '1 hour', now() + interval '5 hours', 4, 2, now() - interval '50 minutes',
        'Lobby and production only'),
    (5, 'PRM-2026-10005', 1, 8, 3, 'Install a replacement HEPA unit', 'REQUESTED',
        now() + interval '4 hours', now() + interval '12 hours', 4, NULL, NULL, NULL),
    (6, 'PRM-2026-10006', 1, 7, 3, 'Yesterday customer familiarisation visit', 'EXPIRED',
        now() - interval '1 day 8 hours', now() - interval '1 day', 4, 2, now() - interval '1 day 9 hours',
        'Completed visit');

INSERT INTO permit_zone (permit_id, zone_id) VALUES
    (1, 2), (1, 3),
    (2, 2),
    (3, 3),
    (4, 1), (4, 2),
    (5, 3),
    (6, 2);

INSERT INTO watchlist_entry (id, person_id, site_id, severity, reason, active_from, active_until, active, created_by_id) VALUES
    (1, 4, 1, 'WATCH', 'Unescorted in a restricted corridor on 18 Nov; identity confirmed, extra scrutiny at the gate',
        now() - interval '20 days', NULL, TRUE, 2),
    (2, 6, NULL, 'DENY', 'Presented a calibration badge that did not match the contractor authorised by the host',
        now() - interval '5 days', NULL, TRUE, 2),
    (3, 5, 1, 'DENY', 'Previous denial superseded after the company confirmed the technician identity',
        now() - interval '80 days', now() - interval '40 days', FALSE, 2);

INSERT INTO gate_event (id, site_id, person_id, permit_id, zone_id, event_type, gate_name, occurred_at, recorded_by_id, note, denial_reason) VALUES
    (1, 1, 4, 1, 3, 'CHECK_IN', 'Gate A', now() - interval '40 minutes', 3, 'Escort: Dana Levi', NULL),
    (2, 1, 6, 3, NULL, 'DENIED', 'Gate B', now() - interval '3 hours', 3, 'Subject is on the DENY list', 'WATCHLIST_DENY'),
    (3, 1, 7, 6, 2, 'CHECK_IN', 'Gate A', now() - interval '1 day 7 hours', 3, NULL, NULL),
    (4, 1, 7, 6, 2, 'CHECK_OUT', 'Gate A', now() - interval '1 day 2 hours', 3, NULL, NULL);

INSERT INTO audit_log (actor_id, action, entity_type, entity_id, site_id, detail, occurred_at) VALUES
    (4, 'PERMIT_REQUESTED', 'PERMIT', '1', 1, 'subject=Omar Haddad', now() - interval '3 hours'),
    (2, 'PERMIT_APPROVED', 'PERMIT', '1', 1, 'WATCH: extra scrutiny', now() - interval '90 minutes'),
    (3, 'GATE_CHECK_IN', 'GATE_EVENT', '1', 1, 'gate=Gate A', now() - interval '40 minutes'),
    (2, 'PERMIT_REJECTED', 'PERMIT', '2', 1, 'SITE_INDUCTION expired', now() - interval '1 day'),
    (2, 'WATCHLIST_ADDED', 'WATCHLIST', '2', NULL, 'DENY Jonas Berg', now() - interval '5 days'),
    (3, 'GATE_DENIED', 'GATE_EVENT', '2', 1, 'WATCHLIST_DENY', now() - interval '3 hours');

SELECT setval('site_id_seq', (SELECT MAX(id) FROM site));
SELECT setval('zone_id_seq', (SELECT MAX(id) FROM zone));
SELECT setval('person_id_seq', (SELECT MAX(id) FROM person));
SELECT setval('app_user_id_seq', (SELECT MAX(id) FROM app_user));
SELECT setval('safety_training_id_seq', (SELECT MAX(id) FROM safety_training));
SELECT setval('permit_id_seq', (SELECT MAX(id) FROM permit));
SELECT setval('gate_event_id_seq', (SELECT MAX(id) FROM gate_event));
SELECT setval('watchlist_entry_id_seq', (SELECT MAX(id) FROM watchlist_entry));
SELECT setval('audit_log_id_seq', (SELECT MAX(id) FROM audit_log));
SELECT setval('permit_ref_seq', 11000);

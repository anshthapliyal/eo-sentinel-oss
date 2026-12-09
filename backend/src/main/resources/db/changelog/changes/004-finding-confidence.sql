--liquibase formatted sql

--changeset ansh-thapliyal:004-finding-confidence-width
-- INSUFFICIENT_EVIDENCE (21 characters) is a valid confidence but did not fit varchar(10), so storing a
-- finding with it failed with a 500. Widen the column and pin the allowed values.
alter table investigation_findings alter column confidence type varchar(25);
alter table investigation_findings add constraint ck_findings_confidence
    check (confidence in ('HIGH', 'MEDIUM', 'LOW', 'INSUFFICIENT_EVIDENCE'));

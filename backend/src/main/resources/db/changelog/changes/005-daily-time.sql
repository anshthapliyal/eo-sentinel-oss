--liquibase formatted sql

--changeset ansh-thapliyal:005-uat-daily-time
-- The runner's daily investigation is scheduled on the laptop at 10:00 IST; record the same time here.
update environments set daily_collection_time = '10:00' where code = 'UAT';

-- Fails like V42 does on a relation fnr without an ident: the failing statement contains no fnr, but PostgreSQL's error
-- detail does ("Key (fnr)=(...) already exists"). DatabaseTest checks that the detail stays out of Flyway's exception.
CREATE TABLE error_detail (fnr VARCHAR(11) PRIMARY KEY);
INSERT INTO error_detail (fnr) VALUES ('${fnr}');
INSERT INTO error_detail (fnr) SELECT fnr FROM error_detail;

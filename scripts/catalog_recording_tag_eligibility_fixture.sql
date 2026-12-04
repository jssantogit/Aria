-- Synthetic PostgreSQL contract fixture, not real catalogue evidence.
BEGIN;
CREATE TEMP TABLE tag(id INTEGER PRIMARY KEY,name TEXT UNIQUE);
CREATE TEMP TABLE recording_tag(recording INT,tag INT,count INT,PRIMARY KEY(recording,tag));
CREATE TEMP TABLE recording(id INT PRIMARY KEY,artist_credit INT,video BOOLEAN);
CREATE TEMP TABLE artist(id INT PRIMARY KEY,gid UUID NOT NULL);
CREATE TEMP TABLE artist_credit(id INT PRIMARY KEY,artist_count INT NOT NULL);
CREATE TEMP TABLE artist_credit_name(artist_credit INT,position INT,artist INT,PRIMARY KEY(artist_credit,position));
CREATE TEMP TABLE isrc(recording INT,isrc TEXT);
CREATE TEMP TABLE track(recording INT,medium INT,position INT NOT NULL DEFAULT 1,is_data_track BOOLEAN NOT NULL DEFAULT false);
CREATE TEMP TABLE medium(id INT PRIMARY KEY,release INT);
CREATE TEMP TABLE "release"(id INT PRIMARY KEY,status INT,release_group INT);
CREATE TEMP TABLE release_status(id INT PRIMARY KEY,name TEXT);
CREATE TEMP TABLE release_group(id INT PRIMARY KEY,type INT);
CREATE TEMP TABLE release_group_primary_type(id INT PRIMARY KEY,name TEXT);
INSERT INTO tag VALUES (1,'jazz fusion'),(2,'jazz fusion rock'),(3,'indie pop');
INSERT INTO release_status VALUES (1,'Official'),(2,'Bootleg');
INSERT INTO release_group_primary_type VALUES (1,'Album'),(2,'Other'),(3,'EP');
INSERT INTO release_group VALUES (1,1),(2,2),(3,3);
INSERT INTO "release" VALUES (1,1,1),(2,1,2),(3,2,1),(4,1,3);
INSERT INTO medium VALUES (1,1),(2,2),(3,3),(4,4),(5,1);
INSERT INTO recording VALUES (1,1,false),(2,1,false),(3,1,true),(4,1,NULL),(5,2,false),(6,1,false),(7,1,false),(8,1,false);
INSERT INTO artist VALUES (10,'00000000-0000-4000-8000-000000000010'),(11,'00000000-0000-4000-8000-000000000011'),(12,'00000000-0000-4000-8000-000000000012');
INSERT INTO artist_credit VALUES (1,2),(2,2);
INSERT INTO artist_credit_name VALUES (1,0,10),(1,1,11),(2,0,12);
INSERT INTO recording_tag VALUES (1,1,2),(2,1,3),(3,1,8),(4,1,2),(5,1,5),(6,1,1),(7,1,-1),(8,2,99),(100,1,1);
INSERT INTO track(recording,medium) VALUES (1,1),(1,5),(2,2),(2,3),(3,1),(4,1),(5,1),(6,4),(7,1),(8,1);
INSERT INTO recording VALUES (9,1,false),(10,1,false),(11,2,false),(12,3,false),(13,1,false),(14,1,false);
INSERT INTO recording_tag VALUES (9,1,7),(10,1,6),(11,1,5),(12,1,2),(13,1,10),(14,1,11);
INSERT INTO track(recording,medium,position,is_data_track) VALUES
 (9,1,1,true),(10,2,1,false),(10,1,1,true),(11,1,1,false),(12,1,1,false),
 (13,1,0,false),(14,1,0,false),(14,1,1,false);
INSERT INTO isrc VALUES (1,'ISRC1'),(1,'ISRC2');

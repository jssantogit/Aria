-- MusicBrainz schema: aggregate only, never return recording identifiers.
-- Match WS/2 Medium::cdtoc_tracks: pregap position 0 and data tracks are not audio evidence.
WITH corpus(tag_name) AS (
 VALUES ('indie pop'), ('alternative rock'), ('trap'), ('house'), ('neo soul'),
 ('jazz fusion'), ('death metal'), ('black metal'), ('baroque'), ('indie folk'), ('dark ambient'), ('post-punk')
), tag_matches AS (
 SELECT c.tag_name,t.id AS tag_id FROM corpus c LEFT JOIN tag t ON t.name=c.tag_name
), candidates AS (
 SELECT tm.tag_name, rt.count AS net_votes, r.artist_credit,
 CASE WHEN r.id IS NULL THEN 'missing_recording'
 WHEN r.video IS NULL THEN 'unknown_video_status'
 WHEN r.video THEN 'video'
 WHEN NOT EXISTS (SELECT 1 FROM artist_credit ac WHERE ac.id=r.artist_credit) THEN 'missing_artist_credit'
 WHEN NOT EXISTS (
   SELECT 1 FROM artist_credit ac WHERE ac.id=r.artist_credit AND ac.artist_count>0
   AND (SELECT COUNT(*) FROM artist_credit_name acn WHERE acn.artist_credit=ac.id)=ac.artist_count
   AND (SELECT MIN(position) FROM artist_credit_name acn WHERE acn.artist_credit=ac.id)=0
   AND (SELECT MAX(position) FROM artist_credit_name acn WHERE acn.artist_credit=ac.id)=ac.artist_count-1
   AND NOT EXISTS (
     SELECT 1 FROM artist_credit_name acn LEFT JOIN artist a ON a.id=acn.artist
     WHERE acn.artist_credit=ac.id AND a.gid IS NULL
   )
 ) THEN 'incomplete_artist_credit'
 WHEN NOT EXISTS (
   SELECT 1 FROM track tr JOIN medium m ON m.id=tr.medium
   JOIN "release" rel ON rel.id=m.release
   JOIN release_status rs ON rs.id=rel.status
   JOIN release_group rg ON rg.id=rel.release_group
   JOIN release_group_primary_type rgpt ON rgpt.id=rg.type
   WHERE tr.recording=r.id AND tr.position > 0 AND tr.is_data_track IS FALSE AND rs.name='Official' AND rgpt.name IN ('Album','EP','Single')
 ) THEN 'no_eligible_release'
 ELSE 'eligible_official_nonvideo' END AS eligibility,
 CASE WHEN EXISTS (SELECT 1 FROM isrc i WHERE i.recording=r.id) THEN 1 ELSE 0 END AS isrc_found
 FROM tag_matches tm JOIN recording_tag rt ON rt.tag=tm.tag_id
 LEFT JOIN recording r ON r.id=rt.recording
), histogram AS (
 SELECT tag_name,eligibility,net_votes,COUNT(*) AS recording_tag_rows,
 COUNT(DISTINCT artist_credit) AS distinct_artist_credits_in_bucket,
 SUM(isrc_found) AS recordings_with_isrc
 FROM candidates GROUP BY tag_name,eligibility,net_votes
)
SELECT tm.tag_name,CASE WHEN tm.tag_id IS NULL THEN 'tag_absent'
 WHEN h.tag_name IS NULL THEN 'no_recording_tags' ELSE 'observed' END AS status,
 h.eligibility,h.net_votes,COALESCE(h.recording_tag_rows,0) AS recording_tag_rows,
 COALESCE(h.distinct_artist_credits_in_bucket,0) AS distinct_artist_credits_in_bucket,
 COALESCE(h.recordings_with_isrc,0) AS recordings_with_isrc
FROM tag_matches tm LEFT JOIN histogram h ON h.tag_name=tm.tag_name
ORDER BY tm.tag_name,h.eligibility,h.net_votes DESC;

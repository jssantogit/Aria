DO $$
BEGIN
 IF (SELECT sum(recording_tag_rows) FROM observed WHERE tag_name='jazz fusion' AND eligibility='eligible_official_nonvideo') IS DISTINCT FROM 4::numeric THEN
  RAISE EXCEPTION 'duplicate release or ISRC inflation, or wrong eligibility';
 END IF;
 IF (SELECT sum(recordings_with_isrc) FROM observed WHERE tag_name='jazz fusion' AND eligibility='eligible_official_nonvideo') IS DISTINCT FROM 1::numeric THEN
  RAISE EXCEPTION 'ISRC inflation';
 END IF;
 IF (SELECT eligibility FROM observed WHERE tag_name='jazz fusion' AND net_votes=3) IS DISTINCT FROM 'no_eligible_release' THEN
  RAISE EXCEPTION 'official status and release type from different paths';
 END IF;
 IF EXISTS (SELECT 1 FROM observed WHERE tag_name='jazz fusion' AND net_votes=5 AND eligibility <> 'incomplete_artist_credit') THEN
  RAISE EXCEPTION 'partial artist credit admitted';
 END IF;
 IF NOT EXISTS (SELECT 1 FROM observed WHERE tag_name='jazz fusion' AND eligibility='missing_artist_credit') THEN
  RAISE EXCEPTION 'missing artist credit state lost';
 END IF;
 IF EXISTS (SELECT 1 FROM observed WHERE tag_name='jazz fusion' AND net_votes IN (6,7)
 AND eligibility <> 'no_eligible_release') THEN
  RAISE EXCEPTION 'data track is not evidence of an eligible audio path';
 END IF;
 IF (SELECT eligibility FROM observed WHERE tag_name='jazz fusion' AND net_votes=10) IS DISTINCT FROM 'no_eligible_release' THEN
  RAISE EXCEPTION 'pregap-only track must not prove audio';
 END IF;
 IF (SELECT eligibility FROM observed WHERE tag_name='jazz fusion' AND net_votes=11) IS DISTINCT FROM 'eligible_official_nonvideo' THEN
  RAISE EXCEPTION 'audio track after pregap must prove audio';
 END IF;
 IF (SELECT count(DISTINCT eligibility) FROM observed WHERE tag_name='jazz fusion' AND eligibility IN ('missing_recording','missing_artist_credit','incomplete_artist_credit','video','unknown_video_status')) <> 5 THEN
  RAISE EXCEPTION 'invalid recording states conflated';
 END IF;
 IF (SELECT status FROM observed WHERE tag_name='indie pop') IS DISTINCT FROM 'no_recording_tags'
 OR (SELECT status FROM observed WHERE tag_name='dark ambient') IS DISTINCT FROM 'tag_absent'
 OR EXISTS (SELECT 1 FROM observed WHERE tag_name='jazz fusion rock') THEN
  RAISE EXCEPTION 'exact tag or absence classification failed';
 END IF;
END $$;
ROLLBACK;

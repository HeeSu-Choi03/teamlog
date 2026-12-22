-- 단톡 사전 고지(A6) 시각: 정리 담당이 고지 메시지를 복사한 때. 대화 올리기는 이 시각 6시간 뒤부터(기획안 R12)
alter table team add column noticed_at timestamptz;
-- 업로드마다 받은 동의 문구 버전(시각은 source.created_at)
alter table source add column consent text;
-- 이미 대화를 올린 팀(개발 데이터)은 고지한 것으로 둔다
update team set noticed_at = created_at where exists (select 1 from source s where s.team_id = team.id);

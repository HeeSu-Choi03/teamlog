-- 슬랙·디스코드 작성자의 다른 이름들(표시 이름, 실명, 사용자 이름): "내 메시지 빼기"를 어느 이름으로든 맞춘다
alter table message add column author_aliases text[];
-- 채널은 정리 담당이 먼저 연결해 두고(위치 없음), 가져오기는 연결된 채널만
alter table slack_channel alter column last_ts drop not null;
alter table discord_channel alter column last_id drop not null;

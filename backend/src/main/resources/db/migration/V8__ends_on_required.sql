-- 끝나는 날은 필수(기획안 R9·292줄): 없던 팀은 만든 날부터 180일로 채운다. 연장은 1번만(최대 30일)
update team set ends_on = (created_at at time zone 'Asia/Seoul')::date + 180 where ends_on is null;
alter table team alter column ends_on set not null;
alter table team add column ends_on_extended boolean not null default false;

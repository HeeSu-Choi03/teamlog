-- 정리(AI)에 이미 보낸 메시지: 다음 정리는 새 메시지만 보낸다
alter table message add column summarized boolean not null default false;
create index message_unsummarized on message (team_id, at) where not summarized;

-- 올린 기록의 메시지 수(빼기 제외)를 소스별로 빨리 세려고
create index message_source_live on message (source_id) where not excluded;

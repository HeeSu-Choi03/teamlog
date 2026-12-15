-- B7 지난번 이후 달라진 것: 정리 시작 때 팀의 마지막 할 일 번호(이보다 큰 번호가 이번에 새로 생긴 할 일)
alter table summarize_job add column todo_from bigint not null default 0;

-- R167: 마감 하루 전 알림이 10분마다 내일 마감인 안 끝난 할 일을 찾는다
create index if not exists todo_due_open on todo (due) where not done;

-- 할 일 알림: 걸린 결정이 바뀌어 다시 확인(RECHECK), 마감 하루 전(DUE_SOON). 둘 다 담당(member_id)에게만
alter table notice drop constraint if exists notice_kind_check;
alter table notice add constraint notice_kind_check check (kind in ('JOIN_REQUEST', 'JOINED', 'SUMMARIZED', 'PROPOSED', 'CONFIRMED', 'RECHECK', 'DUE_SOON'));
-- 마감 알림은 할 일·마감일마다 한 번(서버가 여럿이어도, 같은 이름 할 일이 있어도)
alter table notice add column todo_id bigint references todo(id) on delete cascade, add column on_date date;
create unique index notice_due_once on notice (todo_id, on_date) where kind = 'DUE_SOON';

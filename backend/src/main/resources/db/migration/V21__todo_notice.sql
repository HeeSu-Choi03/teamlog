-- 할 일 알림: 걸린 결정이 바뀌어 다시 확인(RECHECK), 마감 하루 전(DUE_SOON). 둘 다 담당(member_id)에게만
alter table notice drop constraint if exists notice_kind_check;
alter table notice add constraint notice_kind_check check (kind in ('JOIN_REQUEST', 'JOINED', 'SUMMARIZED', 'PROPOSED', 'CONFIRMED', 'RECHECK', 'DUE_SOON'));

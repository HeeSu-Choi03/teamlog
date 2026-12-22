-- D7 팀 삭제 예약: 팀원 모두에게 알림
alter table notice drop constraint if exists notice_kind_check;
alter table notice add constraint notice_kind_check check (kind in ('JOIN_REQUEST', 'JOINED', 'SUMMARIZED', 'PROPOSED', 'CONFIRMED', 'RECHECK', 'DUE_SOON', 'DELETION'));

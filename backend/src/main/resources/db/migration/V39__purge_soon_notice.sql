-- R162: 팀 기록(결정·할 일)이 지워지기 30일 전에 팀원 모두에게 알린다. 사람·날짜마다 한 번
alter table notice drop constraint if exists notice_kind_check;
alter table notice add constraint notice_kind_check check (kind in ('JOIN_REQUEST', 'JOINED', 'SUMMARIZED', 'PROPOSED', 'CONFIRMED', 'RECHECK', 'DUE_SOON', 'DELETION', 'UNCONFIRMED', 'PURGE_SOON'));
create unique index notice_purge_soon_once on notice (team_id, member_id, on_date) where kind = 'PURGE_SOON';

-- R93: 확인된 결정의 확인을 풀면 팀원 모두에게 알린다(확인 풀기 뒤 결정 아님으로 몰래 지우지 못하게)
alter table notice drop constraint if exists notice_kind_check;
alter table notice add constraint notice_kind_check check (kind in ('JOIN_REQUEST', 'JOINED', 'SUMMARIZED', 'PROPOSED', 'CONFIRMED', 'RECHECK', 'DUE_SOON', 'DELETION', 'UNCONFIRMED'));

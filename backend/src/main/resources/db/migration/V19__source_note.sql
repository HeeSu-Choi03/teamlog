-- B18 메시지 1개로 결정 기록: 출처 종류 NOTE(무료 올리기 횟수에 세지 않는다)
alter table source drop constraint if exists source_kind_check;
alter table source add constraint source_kind_check check (kind in ('KAKAO_FILE', 'PASTE', 'SLACK', 'DISCORD', 'MEETING', 'NOTE'));

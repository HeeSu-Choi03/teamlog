-- R119: 자주 도는 조회에 맞춘 인덱스
create index team_member_user on team_member(user_id, status); -- 내 팀 목록·알림(레이아웃이 주기적으로 부름)
create index notice_team_created on notice(team_id, created_at desc); -- 알림 30일 창
create index login_code_norm on login_code((regexp_replace(email, '\+[^@]*@', '@')), created_at); -- 로그인 코드 한도
create index login_code_created on login_code(created_at); -- 매일 정리
create index login_fail_at on login_fail(at);
create index login_session_expires on login_session(expires_at);
create index data_request_done on data_request(done_at) where done_at is not null;
create index data_request_norm on data_request((lower(regexp_replace(trim(contact), '\+[^@]*@', '@'))), created_at); -- 연락처별 하루 3건
create index source_team on source(team_id, created_at desc, id desc); -- 올린 기록
create index team_deletion on team(deletion_scheduled_at) where deletion_scheduled_at is not null; -- 매시 예약 삭제
create index message_aliases on message using gin (author_aliases); -- 계정 잇기의 = any(author_aliases)

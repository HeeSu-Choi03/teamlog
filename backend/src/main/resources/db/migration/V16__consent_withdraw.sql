-- 약관 동의(새 가입자는 AuthService가 agreed_at = null로 넣고, 동의하면 채운다. 기존 행은 동의한 것으로 둔다)와 탈퇴
alter table app_user
    add column agreed_at     timestamptz default now(),
    add column terms_version text,
    add column marketing     boolean not null default false,
    add column deleted_at    timestamptz;
-- 탈퇴하면 메일·카카오 번호를 지우므로 로그인 수단 검사는 탈퇴 전 계정에만
alter table app_user drop constraint if exists app_user_check;
alter table app_user add constraint app_user_login check (kakao_id is not null or email is not null or deleted_at is not null);
-- 기존 행만 동의 처리(지금 있는 계정은 개발용 시험 계정뿐), 앞으로 넣는 행은 기본이 '동의 전'
alter table app_user alter column agreed_at drop default;

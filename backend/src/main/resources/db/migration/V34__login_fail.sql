-- R70 P2-1: 틀린 코드는 (메일, IP)로 센다. 남이 내 메일로 일부러 틀려도 나는 로그인할 수 있게
create table login_fail (
    email text        not null,
    ip    text        not null,
    at    timestamptz not null default now()
);
create index login_fail_email_at on login_fail(email, at);

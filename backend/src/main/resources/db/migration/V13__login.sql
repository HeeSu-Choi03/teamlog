-- 메일 인증 코드: 코드는 해시로만, 10분, 5번 틀리면 끝
create table login_code (
    id         bigserial primary key,
    email      text not null,
    code_hash  text not null,
    attempts   int not null default 0,
    ip         text not null default '',
    created_at timestamptz not null default now(),
    expires_at timestamptz not null,
    used_at    timestamptz
);
create index login_code_email on login_code(email, created_at desc);
create index login_code_ip on login_code(ip, created_at);

-- 로그인 세션: 쿠키의 무작위 토큰을 해시로만 저장
create table login_session (
    token_hash text primary key,
    user_id    bigint not null references app_user(id) on delete cascade,
    created_at timestamptz not null default now(),
    expires_at timestamptz not null
);
create index login_session_user on login_session(user_id);
